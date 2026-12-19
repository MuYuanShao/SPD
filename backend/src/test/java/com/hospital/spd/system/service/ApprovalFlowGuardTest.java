package com.hospital.spd.system.service;

import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.OperatorContextProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;

import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("ApprovalFlowGuard")
class ApprovalFlowGuardTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private OperatorContextProvider operatorContextProvider;

    private ApprovalFlowGuard guard;

    @BeforeEach
    void setUp() {
        guard = new ApprovalFlowGuard(jdbcTemplate, operatorContextProvider);
    }

    @Test
    void firstVoteUsesFrozenQuorumWithoutReadingLiveConfiguration() {
        String key = "purchase-management:order-approval:PO1";
        when(operatorContextProvider.current()).thenReturn(new OperatorContext(
                7L, "reviewer", "127.0.0.1", List.of("ROLE_APPROVER"), 3L, OperatorContext.DATA_SCOPE_ALL));
        when(jdbcTemplate.queryForList(contains("FROM business_approval_run"), eq(key)))
                .thenReturn(List.of(Map.of("currentOrder",1,"status","pending","flowDataScope",OperatorContext.DATA_SCOPE_ALL)));
        var step = new java.util.HashMap<>(roleStep("approver",0));
        step.put("minApprovals",2);
        when(jdbcTemplate.queryForMap(contains("FROM business_approval_step"),eq(key),eq(1))).thenReturn(step);
        when(jdbcTemplate.queryForList(contains("FROM business_approval_vote"),eq(Long.class),eq(key),eq(1),eq(7L)))
                .thenReturn(List.of());
        when(jdbcTemplate.queryForObject(contains("COUNT(*) FROM business_approval_vote"),eq(Long.class),eq(key),eq(1)))
                .thenReturn(1L);
        assertThat(guard.recordDecision("purchase-management","order-approval","PO1",null,99L,true)).isFalse();
        org.mockito.Mockito.verify(jdbcTemplate,org.mockito.Mockito.never())
                .queryForList(contains("FROM approval_flow"),eq("purchase-management"),eq("order-approval"));
    }

    @Test
    @DisplayName("allows a user whose role matches an enabled approval step")
    void should_allow_matching_role_step() {
        when(operatorContextProvider.current()).thenReturn(new OperatorContext(
                7L, "reviewer", "127.0.0.1", List.of("ROLE_APPROVER"), 3L, OperatorContext.DATA_SCOPE_ALL));
        when(jdbcTemplate.queryForList(contains("FROM approval_flow"), eq("purchase-management"), eq("order-approval")))
                .thenReturn(List.of(flow(11L)));
        when(jdbcTemplate.queryForList(contains("FROM approval_flow_step"), eq(11L)))
                .thenReturn(List.of(roleStep("approver", 1)));

        assertThatCode(() -> guard.requireApprovalAccess("purchase-management", "order-approval", null, 99L))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("blocks self approval when the matching step forbids it")
    void should_block_self_approval_when_step_forbids_it() {
        when(operatorContextProvider.current()).thenReturn(new OperatorContext(
                7L, "reviewer", "127.0.0.1", List.of("ROLE_APPROVER"), 3L, OperatorContext.DATA_SCOPE_ALL));
        when(jdbcTemplate.queryForList(contains("FROM approval_flow"), eq("purchase-management"), eq("order-approval")))
                .thenReturn(List.of(flow(11L)));
        when(jdbcTemplate.queryForList(contains("FROM approval_flow_step"), eq(11L)))
                .thenReturn(List.of(roleStep("approver", 0)));

        assertThatThrownBy(() -> guard.requireApprovalAccess("purchase-management", "order-approval", null, 7L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无权审批");
    }

    @Test
    void adminRequiresMatchingStepAndExplicitSelfApproval() {
        when(operatorContextProvider.current()).thenReturn(new OperatorContext(
                1L, "admin", "127.0.0.1", List.of("ROLE_ADMIN"), 1L, OperatorContext.DATA_SCOPE_ALL));
        when(jdbcTemplate.queryForList(contains("FROM approval_flow"), eq("purchase-management"), eq("order-approval")))
                .thenReturn(List.of(flow(11L)));
        when(jdbcTemplate.queryForList(contains("FROM approval_flow_step"), eq(11L)))
                .thenReturn(List.of(roleStep("approver", 1)), List.of(roleStep("admin", 0)), List.of(roleStep("admin", 1)));
        assertThatThrownBy(() -> guard.requireApprovalAccess("purchase-management", "order-approval", null, 99L))
                .hasMessageContaining("无权审批");
        assertThatThrownBy(() -> guard.requireApprovalAccess("purchase-management", "order-approval", null, 1L))
                .hasMessageContaining("无权审批");
        assertThatCode(() -> guard.requireApprovalAccess("purchase-management", "order-approval", null, 1L))
                .doesNotThrowAnyException();
    }

    @Test
    void adminCannotBypassFrozenStep() {
        when(operatorContextProvider.current()).thenReturn(new OperatorContext(
                1L, "admin", "127.0.0.1", List.of("ROLE_ADMIN"), 1L, OperatorContext.DATA_SCOPE_ALL));
        String key = "purchase-management:order-approval:PO1";
        when(jdbcTemplate.queryForList(contains("FROM business_approval_run"), eq(key)))
                .thenReturn(List.of(Map.of("currentOrder",1,"status","pending","flowDataScope",1)));
        when(jdbcTemplate.queryForMap(contains("FROM business_approval_step"),eq(key),eq(1)))
                .thenReturn(roleStep("admin",0), roleStep("approver",1));
        assertThatThrownBy(() -> guard.recordDecision("purchase-management","order-approval","PO1",null,1L,true))
                .hasMessageContaining("无权审批");
        assertThatThrownBy(() -> guard.recordDecision("purchase-management","order-approval","PO1",null,99L,false))
                .hasMessageContaining("无权审批");
    }

    @Test
    @DisplayName("blocks a user whose roles do not match any enabled step")
    void should_block_role_mismatch() {
        when(operatorContextProvider.current()).thenReturn(new OperatorContext(
                8L, "operator", "127.0.0.1", List.of("ROLE_OPERATOR"), 3L, OperatorContext.DATA_SCOPE_ALL));
        when(jdbcTemplate.queryForList(contains("FROM approval_flow"), eq("purchase-management"), eq("order-approval")))
                .thenReturn(List.of(flow(11L)));
        when(jdbcTemplate.queryForList(contains("FROM approval_flow_step"), eq(11L)))
                .thenReturn(List.of(roleStep("approver", 1)));

        assertThatThrownBy(() -> guard.requireApprovalAccess("purchase-management", "order-approval", null, 99L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("无权审批");
    }

    private static Map<String, Object> flow(Long flowId) {
        return Map.of(
                "flowId", flowId,
                "scopeType", "global",
                "scopeId", "default",
                "dataScope", OperatorContext.DATA_SCOPE_ALL
        );
    }

    private static Map<String, Object> roleStep(String roleCode, int allowSelfApprove) {
        return Map.of(
                "approverType", "role",
                "roleId", 5L,
                "roleCode", roleCode,
                "allowSelfApprove", allowSelfApprove,
                "dataScope", OperatorContext.DATA_SCOPE_ALL
        );
    }
}
