package com.hospital.spd.masterdata.service;

import com.hospital.spd.masterdata.*;
import com.hospital.spd.common.OperatorContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ProductApprovalServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    private ProductApprovalService service;

    @Captor
    private ArgumentCaptor<Object[]> argsCaptor;

    @BeforeEach
    void setUp() {
        service = new ProductApprovalService(jdbcTemplate);
        when(jdbcTemplate.queryForObject(contains("manufacturer m JOIN supplier s"), eq(Boolean.class),
                anyLong(), anyLong())).thenReturn(true);
        when(jdbcTemplate.update(
                contains("INSERT INTO pending_product_approval_action"),
                any(Object[].class)
        )).thenReturn(1);
    }

    @Test
    void rejectsNegativeNewAdmissionPriceBeforeWritingApplication() {
        PendingProductApplicationRequest request = new com.fasterxml.jackson.databind.ObjectMapper().convertValue(
                Map.of("productName", "测试商品", "specModel", "S1", "unit", "支", "purchasePrice", "-1"),
                PendingProductApplicationRequest.class);
        assertThatThrownBy(() -> service.createApplication(request)).hasMessageContaining("价格不能为负数");
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void rejectsZeroMinPurchaseQtyBeforeWritingApplication() {
        PendingProductApplicationRequest request = new com.fasterxml.jackson.databind.ObjectMapper().convertValue(
                Map.of("productName", "测试商品", "specModel", "S1", "unit", "支", "minPurchaseQty", "0"),
                PendingProductApplicationRequest.class);
        assertThatThrownBy(() -> service.createApplication(request)).hasMessageContaining("最小采购数量必须为正整数");
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void rejectsZeroMiddlePackageQuantityBeforeWritingApplication() {
        PendingProductApplicationRequest request = new com.fasterxml.jackson.databind.ObjectMapper().convertValue(
                Map.of("productName", "测试商品", "specModel", "S1", "unit", "支", "conversionRate", "0"),
                PendingProductApplicationRequest.class);
        assertThatThrownBy(() -> service.createApplication(request)).hasMessageContaining("中包装数量必须为正整数");
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void rejectsNegativePurchasePackageQtyBeforeWritingApplication() {
        PendingProductApplicationRequest request = new com.fasterxml.jackson.databind.ObjectMapper().convertValue(
                Map.of("productName", "测试商品", "specModel", "S1", "unit", "支", "purchasePackageQty", "-1"),
                PendingProductApplicationRequest.class);
        assertThatThrownBy(() -> service.createApplication(request)).hasMessageContaining("采购包装数量必须为正整数");
        verifyNoInteractions(jdbcTemplate);
    }

    // ==================== Helper: build common test data ====================

    private List<ApprovalTimelineNode> timelineForStatus(String status) {
        return switch (status) {
            case "rejected", "returned" -> List.of(
                    new ApprovalTimelineNode("提交申请", "申请人1", "2025-06-01 10:00", "done"),
                    new ApprovalTimelineNode("审批结束", statusLabel(status), "-", "reject")
            );
            case "approved" -> List.of(
                    new ApprovalTimelineNode("提交申请", "申请人1", "2025-06-01 10:00", "done"),
                    new ApprovalTimelineNode("初审", "通过", "-", "done"),
                    new ApprovalTimelineNode("复审", "通过", "-", "done"),
                    new ApprovalTimelineNode("审批通过", "已完成", "-", "done")
            );
            default -> {
                if ("pending_initial".equals(status)) {
                    yield List.of(
                            new ApprovalTimelineNode("提交申请", "申请人1", "2025-06-01 10:00", "done"),
                            new ApprovalTimelineNode("初审", "待审批", "-", "active"),
                            new ApprovalTimelineNode("复审", "待处理", "-", "wait"),
                            new ApprovalTimelineNode("审批通过", "已处理", "-", "wait")
                    );
                }
                yield List.of(
                        new ApprovalTimelineNode("提交申请", "申请人1", "2025-06-01 10:00", "done"),
                        new ApprovalTimelineNode("初审", "初审通过", "-", "done"),
                        new ApprovalTimelineNode("复审", "待审批", "-", "active"),
                        new ApprovalTimelineNode("审批通过", "已处理", "-", "wait")
                );
            }
        };
    }

    private PendingProductApplicationDetail detail(String status, String applicationType) {
        return new PendingProductApplicationDetail(
                "APP001", applicationType, status,
                statusLabel(status), "测试商品", "P001",
                "10ml/支", "品牌A", "厂家A", "供应商A",
                "支", BigDecimal.valueOf(100), BigDecimal.valueOf(150), BigDecimal.ONE,
                "箱", BigDecimal.valueOf(10), null, "UDI001", "注册证号001", "2025-12-31",
                "生产许可001", "经营许可001",
                true, true, true, "合同001",
                "一级", "二级", "三级", true, "招采001", 2,
                false, false, false, "常温",
                "申请人1", "2025-06-01 10:00",
                null, null, null, null, null,
                List.of(),
                timelineForStatus(status),
                true
        );
    }

    private String statusLabel(String status) {
        return switch (status) {
            case "pending_initial" -> "待审批";
            case "pending_final" -> "流转中";
            case "rejected" -> "已驳回";
            case "returned" -> "退回修改";
            case "approved" -> "已通过";
            default -> status;
        };
    }

    private PendingProductApplicationRequest validApplicationRequest() {
        return new PendingProductApplicationRequest(
                "new", "P001", "测试商品", "10ml/支",
                "品牌A", "厂家A", "供应商A",
                "支", BigDecimal.valueOf(100), BigDecimal.valueOf(150), BigDecimal.ONE,
                "箱", BigDecimal.valueOf(10), null, "UDI001", "注册证号001", java.time.LocalDate.now().plusYears(1).toString(),
                "生产许可001", "经营许可001",
                true, true, true, "合同001",
                "一级", "二级", "三级", true, "招采001", 2,
                false, false, false, "常温", "新增测试商品"
        );
    }

    @ParameterizedTest
    @CsvSource({"pending_step_1,true", "pending_step_2,true", "pending_step_3,false"})
    void legacyDetailUsesOriginalStepsAndPermissions(String status, boolean authorized) throws Exception {
        var routes = mock(CatalogApprovalRouteService.class);
        var guard = mock(com.hospital.spd.system.service.ApprovalFlowGuard.class);
        service = new ProductApprovalService(jdbcTemplate, OperatorContext::system, guard,
                null, null, routes, null, null, null);
        var rs = mock(java.sql.ResultSet.class);
        when(rs.getLong("application_id")).thenReturn(100L);
        when(rs.getInt("approval_round")).thenReturn(1);
        when(rs.getLong("submit_by")).thenReturn(9L);
        when(rs.getLong("submit_dept_id")).thenReturn(20L);
        when(rs.getString("application_no")).thenReturn("APP001");
        when(rs.getString("approval_status")).thenReturn(status);
        when(routes.isLegacyDynamicRoute(100L, 1, status)).thenReturn(true);
        when(jdbcTemplate.queryForList(contains("COUNT(s.step_id)"), eq("pending-product-catalog"), eq("initial-review")))
                .thenReturn(List.of(Map.of("flowId", 14L)));
        when(jdbcTemplate.queryForList(contains("SELECT step_order AS stepOrder"), eq(14L)))
                .thenReturn(List.of(Map.of("stepOrder", 1, "stepName", "一审"),
                        Map.of("stepOrder", 2, "stepName", "二审"),
                        Map.of("stepOrder", 3, "stepName", "三审")));
        int order = Integer.parseInt(status.substring("pending_step_".length()));
        when(guard.hasApprovalAccess("pending-product-catalog", "initial-review", order, 20L, 9L))
                .thenReturn(authorized);
        when(jdbcTemplate.queryForObject(contains("a.application_id"), any(RowMapper.class), eq("APP001")))
                .thenAnswer(call -> ((RowMapper<PendingProductApplicationDetail>) call.getArgument(1)).mapRow(rs, 0));

        var result = service.getDetail("APP001");

        assertThat(result.applicationNo()).isEqualTo("APP001");
        assertThat(result.canApprove()).isEqualTo(authorized);
        assertThat(result.timeline().get(order).status()).isEqualTo("active");
        verify(routes, never()).ensureLegacyRoute(anyLong(), anyInt(), any(), any(), any());
        verify(guard).hasApprovalAccess("pending-product-catalog", "initial-review", order, 20L, 9L);
    }

    @Test
    void legacyApprovalAdvancesWithoutReconstructingSnapshot() {
        var routes = mock(CatalogApprovalRouteService.class);
        var guard = mock(com.hospital.spd.system.service.ApprovalFlowGuard.class);
        var audit = mock(com.hospital.spd.common.service.AuditLogService.class);
        service = spy(new ProductApprovalService(jdbcTemplate, OperatorContext::system, guard,
                new ProductCodeService(jdbcTemplate), null, routes, audit, null, null));
        doReturn(detail("pending_step_1", "新品准入")).when(service).getDetail("APP001");
        when(jdbcTemplate.queryForMap(contains("FOR UPDATE"), eq("APP001")))
                .thenReturn(Map.of("applicationId", 100L, "approvalRound", 1, "submitBy", 9L,
                        "documentDeptId", 20L, "applicationType", "新品准入"));
        when(routes.isLegacyDynamicRoute(100L, 1, "pending_step_1")).thenReturn(true);
        when(jdbcTemplate.queryForObject(contains("SELECT submit_by"), eq(Long.class), eq("APP001")))
                .thenReturn(9L);

        var result = service.processAction("APP001", new PendingProductApprovalActionRequest("approve", "同意"));

        assertThat(result.get("status")).isEqualTo("pending_step_2");
        verify(guard).requireApprovalAccess("pending-product-catalog", "initial-review", 1, 20L, 9L);
        verify(routes, never()).ensureLegacyRoute(anyLong(), anyInt(), any(), any(), any());
        verify(routes, never()).completeAndAdvance(anyLong(), anyInt(), anyInt());
    }

    @Test
    void legacyEditStillRequiresApprovalPermission() {
        var routes = mock(CatalogApprovalRouteService.class);
        var guard = mock(com.hospital.spd.system.service.ApprovalFlowGuard.class);
        service = spy(new ProductApprovalService(jdbcTemplate, OperatorContext::system, guard,
                new ProductCodeService(jdbcTemplate), null, routes, null, null, null));
        doReturn(detail("pending_step_1", "新品准入")).when(service).getDetail("APP001");
        when(jdbcTemplate.queryForMap(contains("a.application_id AS applicationId"), eq("APP001")))
                .thenReturn(Map.of("applicationId", 100L, "approvalRound", 1, "submitBy", 9L,
                        "documentDeptId", 20L, "applicationType", "新品准入"));
        when(routes.isLegacyDynamicRoute(100L, 1, "pending_step_1")).thenReturn(true);
        doThrow(new IllegalArgumentException("当前用户无权审批该节点")).when(guard)
                .requireApprovalAccess("pending-product-catalog", "initial-review", 1, 20L, 9L);

        assertThatThrownBy(() -> service.updateApplicationData("APP001", validApplicationRequest()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("无权审批");
        verify(jdbcTemplate, never()).update(contains("UPDATE pending_product_application"), any(Object[].class));
    }

    // ======================== getDetail ========================

    @Nested
    @DisplayName("申请单详情 getDetail()")
    class GetDetailTest {

        @Test
        void mapsRecordedActorOpinionTimeAndPreservesOptionalPrice() throws Exception {
            var row = mock(java.sql.ResultSet.class);
            when(row.getString("approval_status")).thenReturn("approved");
            when(row.getString("spec_model")).thenReturn("10 ml");
            when(row.getInt("approval_round")).thenReturn(1);
            when(row.getTimestamp("submit_time")).thenReturn(java.sql.Timestamp.valueOf("2026-11-01 10:00:00"));
            var action = mock(java.sql.ResultSet.class);
            when(action.getInt("approval_round")).thenReturn(1);
            when(action.getInt("step_order")).thenReturn(1);
            when(action.getString("step_name")).thenReturn("采购审批");
            when(action.getString("action")).thenReturn("approve");
            when(action.getString("actor")).thenReturn("张敏");
            when(action.getString("opinion")).thenReturn("资料齐全");
            when(action.getTimestamp("action_time")).thenReturn(java.sql.Timestamp.valueOf("2026-11-01 11:23:45"));
            when(jdbcTemplate.query(contains("FROM pending_product_approval_action h"), any(RowMapper.class), eq(0L)))
                    .thenAnswer(call -> List.of(((RowMapper<?>) call.getArgument(1)).mapRow(action, 0)));
            when(jdbcTemplate.queryForObject(contains("a.application_id"), any(RowMapper.class), eq("APP001")))
                    .thenAnswer(call -> ((RowMapper<?>) call.getArgument(1)).mapRow(row, 0));

            assertThat(ProductApprovalMapper.mapRow(row, "").specModel()).isEqualTo("10 ml");
            var detail = service.getDetail("APP001");
            assertThat(detail.retailPrice()).isNull();
            assertThat(detail.timeline()).contains(new ApprovalTimelineNode("第1轮 · 采购审批 · 通过",
                    "张敏", "2026-11-01 11:23:45", "done", "资料齐全"));
            when(row.getBigDecimal("retail_price")).thenReturn(BigDecimal.ZERO);
            assertThat(service.getDetail("APP001").retailPrice()).isEqualByComparingTo(BigDecimal.ZERO);
        }

        @ParameterizedTest
        @CsvSource({
                "returned,9,ROLE_OPERATOR,true",
                "returned,42,ROLE_ADMIN,true",
                "returned,42,ROLE_OPERATOR,false",
                "approved,9,ROLE_OPERATOR,false"
        })
        void exposesResubmitPermissionOnlyForAllowedReturnedApplications(
                String status, long operatorId, String role, boolean expected) throws Exception {
            service = new ProductApprovalService(jdbcTemplate, () ->
                    new OperatorContext(operatorId, "operator", "127.0.0.1",
                            List.of(role), 8L, OperatorContext.DATA_SCOPE_ALL));
            var rs = mock(java.sql.ResultSet.class);
            when(rs.getString("approval_status")).thenReturn(status);
            when(rs.getLong("submit_by")).thenReturn(9L);
            when(jdbcTemplate.queryForObject(contains("a.application_id"), any(RowMapper.class), eq("APP001")))
                    .thenAnswer(call -> ((RowMapper<PendingProductApplicationDetail>) call.getArgument(1)).mapRow(rs, 0));

            if (status.equals("returned") && operatorId != 9L && !"ROLE_ADMIN".equals(role)) {
                assertThatThrownBy(() -> service.getDetail("APP001"))
                        .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
                return;
            }
            assertThat(service.getDetail("APP001").canResubmit()).isEqualTo(expected);
        }

        @Test
        @DisplayName("待初审状态返回正确时间线")
        void should_return_detail_with_pending_initial_timeline() {
            PendingProductApplicationDetail expected = detail("pending_initial", "新品准入");

            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(expected);

            PendingProductApplicationDetail result = service.getDetail("APP001");

            assertThat(result.applicationNo()).isEqualTo("APP001");
            assertThat(result.approvalStatus()).isEqualTo("pending_initial");
            assertThat(result.statusLabel()).isEqualTo("待审批");
            assertThat(result.timeline()).hasSize(4);
            assertThat(result.timeline().get(1).title()).isEqualTo("初审");
            assertThat(result.timeline().get(1).status()).isEqualTo("active");
        }

        @Test
        @DisplayName("待终审状态返回正确时间线")
        void should_return_detail_with_pending_final_timeline() {
            PendingProductApplicationDetail expected = detail("pending_final", "新品准入");

            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(expected);

            PendingProductApplicationDetail result = service.getDetail("APP001");

            assertThat(result.approvalStatus()).isEqualTo("pending_final");
            assertThat(result.timeline().get(1).status()).isEqualTo("done");
            assertThat(result.timeline().get(2).status()).isEqualTo("active");
        }

        @Test
        @DisplayName("已驳回状态返回正确时间线")
        void should_return_detail_with_rejected_timeline() {
            PendingProductApplicationDetail expected = detail("rejected", "新品准入");

            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(expected);

            PendingProductApplicationDetail result = service.getDetail("APP001");

            assertThat(result.approvalStatus()).isEqualTo("rejected");
            assertThat(result.statusLabel()).isEqualTo("已驳回");
            assertThat(result.timeline()).hasSize(2);
            assertThat(result.timeline().get(1).status()).isEqualTo("reject");
        }

        @Test
        @DisplayName("已通过状态返回正确时间线")
        void should_return_detail_with_approved_timeline() {
            PendingProductApplicationDetail expected = detail("approved", "新品准入");

            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(expected);

            PendingProductApplicationDetail result = service.getDetail("APP001");

            assertThat(result.approvalStatus()).isEqualTo("approved");
            assertThat(result.statusLabel()).isEqualTo("已通过");
            assertThat(result.timeline()).hasSize(4);
            assertThat(result.timeline().get(3).status()).isEqualTo("done");
        }
    }

    // ======================== listApplications ========================

    @Nested
    @DisplayName("分页申请列表 listApplications()")
    class ListApplicationsTest {

        @SuppressWarnings("unchecked")
        @Test
        @DisplayName("todo 范围查询待审批列表")
        void should_list_pending_applications_when_scope_todo() {
            // Arrange
            List<PendingProductApplicationRow> rows = List.of(
                    new PendingProductApplicationRow("APP001", "新品准入", "测试商品",
                            "供应商A", "申请人1", "2025-06-01 10:00", "待审批", "orange", true, null, null)
            );

            when(jdbcTemplate.query(
                    contains("SELECT a.application_no"),
                    any(RowMapper.class),
                    any(Object[].class)
            )).thenReturn(rows);

            when(jdbcTemplate.queryForObject(
                    contains("FROM pending_product_application a"),
                    eq(Long.class),
                    any(Object[].class)
            )).thenReturn(1L);

            Map<String, Integer> counts = new java.util.HashMap<>();
            counts.put("新品准入", 3);
            counts.put("信息变更", 1);

            when(jdbcTemplate.query(
                    contains("application_type, COUNT(*)"),
                    any(ResultSetExtractor.class), any(Object[].class)
            )).thenReturn(counts);

            Map<String, Integer> mineCounts = new java.util.HashMap<>();
            mineCounts.put("mine_pending", 2);
            mineCounts.put("mine_returned", 0);
            mineCounts.put("mine_approved", 5);

            when(jdbcTemplate.query(
                    contains("SUM(CASE WHEN"),
                    any(ResultSetExtractor.class),
                    any(Object[].class)
            )).thenReturn(mineCounts);

            when(jdbcTemplate.queryForObject(
                    contains("SELECT COUNT(*)"),
                    eq(Integer.class),
                    any(Object[].class)
            )).thenReturn(10);

            // Act
            PendingProductApplicationPage result = service.listApplications("new", "todo", "", "");

            // Assert
            assertThat(result).isNotNull();
            assertThat(result.rows()).hasSize(1);
            assertThat(result.rows().get(0).no()).isEqualTo("APP001");
            assertThat(result.typeCounts()).hasSize(9);

            PendingProductTypeCount newCount = result.typeCounts().stream()
                    .filter(tc -> "new".equals(tc.key())).findFirst().orElseThrow();
            assertThat(newCount.count()).isEqualTo(3);

            PendingProductTypeCount minePending = result.typeCounts().stream()
                    .filter(tc -> "mine-pending".equals(tc.key())).findFirst().orElseThrow();
            assertThat(minePending.count()).isEqualTo(2);

            PendingProductTypeCount handled = result.typeCounts().stream()
                    .filter(tc -> "handled".equals(tc.key())).findFirst().orElseThrow();
            assertThat(handled.count()).isEqualTo(10);
        }

        @SuppressWarnings("unchecked")
        @Test
        @DisplayName("mine 范围查询我的待处理")
        void should_list_mine_applications_when_scope_mine() {
            when(jdbcTemplate.query(
                    contains("SELECT a.application_no"),
                    any(RowMapper.class),
                    any(Object[].class)
            )).thenReturn(List.of());

            when(jdbcTemplate.queryForObject(
                    contains("FROM pending_product_application a"),
                    eq(Long.class),
                    any(Object[].class)
            )).thenReturn(0L);

            when(jdbcTemplate.query(
                    contains("application_type, COUNT(*)"),
                    any(ResultSetExtractor.class), any(Object[].class)
            )).thenReturn(new java.util.HashMap<>());

            Map<String, Integer> mineCounts = new java.util.HashMap<>();
            mineCounts.put("mine_pending", 1);
            mineCounts.put("mine_returned", 2);
            mineCounts.put("mine_approved", 3);

            when(jdbcTemplate.query(
                    contains("SUM(CASE WHEN"),
                    any(ResultSetExtractor.class),
                    any(Object[].class)
            )).thenReturn(mineCounts);

            when(jdbcTemplate.queryForObject(
                    contains("SELECT COUNT(*)"),
                    eq(Integer.class),
                    any(Object[].class)
            )).thenReturn(6);

            PendingProductApplicationPage result = service.listApplications("new", "mine", "pending", "");

            assertThat(result.rows()).isEmpty();
            PendingProductTypeCount mineReturned = result.typeCounts().stream()
                    .filter(tc -> "mine-returned".equals(tc.key())).findFirst().orElseThrow();
            assertThat(mineReturned.count()).isEqualTo(2);
        }

        @SuppressWarnings("unchecked")
        @Test
        @DisplayName("handled 范围查询已处理列表")
        void should_list_handled_applications_when_scope_handled() {
            when(jdbcTemplate.query(
                    contains("SELECT a.application_no"),
                    any(RowMapper.class),
                    any(Object[].class)
            )).thenReturn(List.of());

            when(jdbcTemplate.queryForObject(
                    contains("FROM pending_product_application a"),
                    eq(Long.class),
                    any(Object[].class)
            )).thenReturn(0L);

            when(jdbcTemplate.query(
                    contains("application_type, COUNT(*)"),
                    any(ResultSetExtractor.class), any(Object[].class)
            )).thenReturn(new java.util.HashMap<>());

            Map<String, Integer> mineCounts = new java.util.HashMap<>();
            mineCounts.put("mine_pending", 0);
            mineCounts.put("mine_returned", 0);
            mineCounts.put("mine_approved", 0);

            when(jdbcTemplate.query(
                    contains("SUM(CASE WHEN"),
                    any(ResultSetExtractor.class),
                    any(Object[].class)
            )).thenReturn(mineCounts);

            when(jdbcTemplate.queryForObject(
                    contains("SELECT COUNT(*)"),
                    eq(Integer.class),
                    any(Object[].class)
            )).thenReturn(15);

            PendingProductApplicationPage result = service.listApplications("new", "handled", "", "");

            PendingProductTypeCount handled = result.typeCounts().stream()
                    .filter(tc -> "handled".equals(tc.key())).findFirst().orElseThrow();
            assertThat(handled.count()).isEqualTo(15);
        }

        @SuppressWarnings("unchecked")
        @Test
        @DisplayName("我审批只查询当前用户留下审批动作的申请")
        void handled_scope_is_restricted_to_current_operator_actions() {
            service = new ProductApprovalService(jdbcTemplate, () ->
                    new OperatorContext(42L, "device-reviewer", "127.0.0.1",
                            List.of("ROLE_DEVICE_REVIEW"), 8L, OperatorContext.DATA_SCOPE_ALL));
            when(jdbcTemplate.query(contains("SELECT a.application_no"), any(RowMapper.class), any(Object[].class)))
                    .thenReturn(List.of());
            when(jdbcTemplate.queryForObject(contains("FROM pending_product_application a"),
                    eq(Long.class), any(Object[].class))).thenReturn(0L);
            when(jdbcTemplate.query(contains("application_type, COUNT(*)"), any(ResultSetExtractor.class), any(Object[].class)))
                    .thenReturn(new java.util.HashMap<>());
            when(jdbcTemplate.query(contains("SUM(CASE WHEN"), any(ResultSetExtractor.class), any(Object[].class)))
                    .thenReturn(new java.util.HashMap<>());
            when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), any(Object[].class))).thenReturn(0);

            service.listApplications("new", "handled", "", "");

            verify(jdbcTemplate).queryForObject(
                    argThat(sql -> sql.contains("pending_product_approval_action")
                            && sql.contains("actor_id")),
                    eq(Long.class),
                    eq(42L));
        }

        @SuppressWarnings("unchecked")
        @Test
        @DisplayName("关键词搜索过滤")
        void should_filter_by_keyword() {
            when(jdbcTemplate.query(
                    contains("SELECT a.application_no"),
                    any(RowMapper.class),
                    any(Object[].class)
            )).thenReturn(List.of());

            when(jdbcTemplate.queryForObject(
                    contains("FROM pending_product_application a"),
                    eq(Long.class),
                    any(Object[].class)
            )).thenReturn(0L);

            when(jdbcTemplate.query(
                    contains("application_type, COUNT(*)"),
                    any(ResultSetExtractor.class), any(Object[].class)
            )).thenReturn(new java.util.HashMap<>());

            Map<String, Integer> mineCounts = new java.util.HashMap<>();
            mineCounts.put("mine_pending", 0);
            mineCounts.put("mine_returned", 0);
            mineCounts.put("mine_approved", 0);

            when(jdbcTemplate.query(
                    contains("SUM(CASE WHEN"),
                    any(ResultSetExtractor.class),
                    any(Object[].class)
            )).thenReturn(mineCounts);

            when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), any(Object[].class))).thenReturn(0);

            PendingProductApplicationPage result = service.listApplications("new", "todo", "", "测试");

            assertThat(result).isNotNull();
        }

        @SuppressWarnings("unchecked")
        @Test
        @DisplayName("本人待办只包含当前节点授权且本人尚未处理的申请")
        void todo_scope_is_restricted_to_current_step_and_unhandled_actor() {
            service = new ProductApprovalService(jdbcTemplate, () ->
                    new OperatorContext(42L, "device-reviewer", "127.0.0.1",
                            List.of("ROLE_DEVICE_REVIEW"), 8L, OperatorContext.DATA_SCOPE_ALL));
            when(jdbcTemplate.query(contains("SELECT a.application_no"), any(RowMapper.class), any(Object[].class)))
                    .thenReturn(List.of());
            when(jdbcTemplate.queryForObject(contains("FROM pending_product_application a"),
                    eq(Long.class), any(Object[].class))).thenReturn(0L);
            when(jdbcTemplate.query(contains("application_type, COUNT(*)"), any(ResultSetExtractor.class), any(Object[].class)))
                    .thenReturn(new java.util.HashMap<>());
            when(jdbcTemplate.query(contains("SUM(CASE WHEN"), any(ResultSetExtractor.class), any(Object[].class)))
                    .thenReturn(new java.util.HashMap<>());
            when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), any(Object[].class))).thenReturn(0);

            service.listApplications("new", "todo", "", "");
            verify(jdbcTemplate).query(argThat((String sql) -> sql.contains("GROUP BY a.application_type")
                            && sql.contains("own_action.actor_id = ?")
                            && sql.contains("step.route_status='pending'")
                            && sql.contains("step.approver_type='dept_manager'")
                            && sql.contains("step.allow_self_approve")
                            && sql.contains("step.data_scope")),
                    any(ResultSetExtractor.class),
                    eq(42L), eq(42L), eq(42L), eq("device_review"), eq(42L), eq(8L), eq(42L), eq(8L));

            verify(jdbcTemplate).queryForObject(
                    argThat(sql -> sql.contains("NOT EXISTS")
                            && sql.contains("pending_product_approval_action")
                            && sql.contains("pending_product_approval_route_step")
                            && sql.contains("step_order")),
                    eq(Long.class), any(Object[].class));
        }
    }

    // ======================== createApplication ========================

    @Nested
    @DisplayName("创建申请 createApplication()")
    class CreateApplicationTest {

        @Test
        @DisplayName("创建申请成功返回申请单号")
        void should_create_application_successfully() {
            PendingProductApplicationRequest request = validApplicationRequest();

            // nextApplicationNo
            when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), any(Object[].class))).thenReturn(0);
            // findIdByName manufacturer
            when(jdbcTemplate.queryForList(
                    contains("manufacturer_id FROM manufacturer"),
                    eq(Long.class), any(Object[].class))
            ).thenReturn(List.of(10L));
            // findIdByName supplier
            when(jdbcTemplate.queryForList(
                    contains("supplier_id FROM supplier"),
                    eq(Long.class), any(Object[].class))
            ).thenReturn(List.of(20L));
            // ensureCategory
            when(jdbcTemplate.queryForList(
                    contains("FROM product_category"),
                    eq(Long.class), any(Object[].class))
            ).thenReturn(List.of(30L));
            // insert
            when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);

            Map<String, Object> result = service.createApplication(request);

            assertThat(result).containsKey("applicationNo");
            assertThat((String) result.get("applicationNo")).startsWith("SP");
        }

        @Test
        @DisplayName("缺少必填字段抛出异常")
        void should_throw_when_required_fields_missing() {
            PendingProductApplicationRequest request = new PendingProductApplicationRequest(
                    "new", "", "测试商品", "10ml/支",
                    null, null, null,
                    "", null, null, null,
                    null, null, null, null, null, null,
                    null, null,
                    null, null, null, null,
                    null, null, null, null, null, null,
                    null, null, null, null, null
            );

            assertThatThrownBy(() -> service.createApplication(request))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("必填项");
        }

        @Test
        @DisplayName("商品编码为空时取招采子编码回填")
        void should_backfill_product_code_from_tender_sub_code_when_blank() {
            PendingProductApplicationRequest request = new PendingProductApplicationRequest(
                    "new", "", "测试商品", "10ml/支",
                    "品牌A", "厂家A", "供应商A",
                    "支", BigDecimal.valueOf(100), BigDecimal.valueOf(150), BigDecimal.ONE,
                    "箱", BigDecimal.valueOf(10), null, "UDI001", "注册证号001", java.time.LocalDate.now().plusYears(1).toString(),
                    "生产许可001", "经营许可001",
                    true, true, true, "合同001",
                    "一级", "二级", "三级", true, "招采子编码X", 2,
                    false, false, false, "常温", "新增测试商品"
            );

            when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), any(Object[].class))).thenReturn(0);
            when(jdbcTemplate.queryForList(contains("manufacturer_id FROM manufacturer"), eq(Long.class), any(Object[].class)))
                    .thenReturn(List.of(10L));
            when(jdbcTemplate.queryForList(contains("supplier_id FROM supplier"), eq(Long.class), any(Object[].class)))
                    .thenReturn(List.of(20L));
            when(jdbcTemplate.queryForList(contains("FROM product_category"), eq(Long.class), any(Object[].class)))
                    .thenReturn(List.of(30L));
            when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);

            Map<String, Object> result = service.createApplication(request);

            assertThat(result.get("productCode")).isEqualTo("招采子编码X");
            verify(jdbcTemplate).update(contains("INSERT INTO pending_product_application"),
                    argsCaptor.capture());
            assertThat(argsCaptor.getValue()).contains("招采子编码X");
        }

        @Test
        @DisplayName("商品编码与招采子编码皆为空时自动生成 SPD 编码")
        void should_generate_spd_code_when_code_and_tender_blank() {
            PendingProductApplicationRequest request = new PendingProductApplicationRequest(
                    "new", "", "测试商品", "10ml/支",
                    "品牌A", "厂家A", "供应商A",
                    "支", BigDecimal.valueOf(100), BigDecimal.valueOf(150), BigDecimal.ONE,
                    "箱", BigDecimal.valueOf(10), null, "UDI001", "注册证号001", java.time.LocalDate.now().plusYears(1).toString(),
                    "生产许可001", "经营许可001",
                    true, true, true, "合同001",
                    "一级", "二级", "三级", true, "", 2,
                    false, false, false, "常温", "新增测试商品"
            );

            when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), any(Object[].class))).thenReturn(0);
            when(jdbcTemplate.queryForList(contains("manufacturer_id FROM manufacturer"), eq(Long.class), any(Object[].class)))
                    .thenReturn(List.of(10L));
            when(jdbcTemplate.queryForList(contains("supplier_id FROM supplier"), eq(Long.class), any(Object[].class)))
                    .thenReturn(List.of(20L));
            when(jdbcTemplate.queryForList(contains("FROM product_category"), eq(Long.class), any(Object[].class)))
                    .thenReturn(List.of(30L));
            when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);

            Map<String, Object> result = service.createApplication(request);

            assertThat(result.get("productCode")).isEqualTo("SPD000001");
        }

        @Test
        @DisplayName("回填的商品编码已被占用时拒绝创建")
        void should_reject_when_resolved_product_code_already_used() {
            PendingProductApplicationRequest request = validApplicationRequest();

            when(jdbcTemplate.queryForObject(contains("FROM product WHERE product_code"),
                    eq(Integer.class), any(Object[].class))).thenReturn(1);

            assertThatThrownBy(() -> service.createApplication(request))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("商品编码已存在");
        }

        @Test
        @DisplayName("高值耗材设置为定数管理抛出异常")
        void should_throw_when_quota_managed_with_high_value() {
            PendingProductApplicationRequest request = new PendingProductApplicationRequest(
                    "new", "P001", "测试商品", "10ml/支",
                    null, null, null,
                    "支", null, null, null,
                    null, null, null, null, null, null,
                    null, null,
                    null, null, null, null,
                    null, null, null, null, null, null,
                    true, false, true, null, "测试"
            );

            // Stub calls needed before validateQuotaEligibility is reached
            when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), any(Object[].class))).thenReturn(0);
            when(jdbcTemplate.queryForList(anyString(), eq(Long.class), any(Object[].class))).thenReturn(List.of(99L));

            assertThatThrownBy(() -> service.createApplication(request))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("高值耗材或冷链耗材不能设置为定数管理");
        }

        @Test
        @DisplayName("商品名称规格单价注册证厂家供应商完全一致时判定目录已存在")
        void should_throw_when_same_catalog_already_exists() {
            PendingProductApplicationRequest request = validApplicationRequest();

            when(jdbcTemplate.queryForObject(
                    contains("pending_product_application WHERE application_no"),
                    eq(Integer.class),
                    any(Object[].class)
            )).thenReturn(0);
            when(jdbcTemplate.queryForList(anyString(), eq(Long.class), any(Object[].class))).thenReturn(List.of(99L));
            when(jdbcTemplate.queryForObject(
                    contains("FROM product p"),
                    eq(Integer.class),
                    any(Object[].class)
            )).thenReturn(1);

            assertThatThrownBy(() -> service.createApplication(request))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("商品目录已存在");
        }

        @Test
        @DisplayName("待审批目录已有相同商品时判定目录已存在")
        void should_throw_when_same_pending_application_already_exists() {
            PendingProductApplicationRequest request = validApplicationRequest();

            when(jdbcTemplate.queryForObject(
                    contains("FROM product p"),
                    eq(Integer.class),
                    any(Object[].class)
            )).thenReturn(0);
            when(jdbcTemplate.queryForObject(
                    contains("FROM pending_product_application a"),
                    eq(Integer.class),
                    any(Object[].class)
            )).thenReturn(1);

            assertThatThrownBy(() -> service.createApplication(request))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("商品目录已存在");
            verify(jdbcTemplate).queryForObject(
                    argThat(sql -> sql.contains("FROM pending_product_application a")
                            && sql.contains("COALESCE(NULLIF(TRIM(a.registration_no), ''), '') = ?")
                            && sql.contains("COALESCE(TRIM(s.supplier_name), TRIM(a.supplier_name))")),
                    eq(Integer.class),
                    any(Object[].class)
            );
        }
    }

    // ======================== processAction (THE KEY TEST) ========================

    @Nested
    @DisplayName("审批动作 processAction()")
    class ProcessActionTest {

        private PendingProductApprovalActionRequest action(String action, String opinion) {
            return new PendingProductApprovalActionRequest(action, opinion);
        }

        @Test
        @DisplayName("驳回：状态变为 rejected，必须填写意见")
        void should_reject_application_when_action_is_reject() {
            // Arrange
            PendingProductApplicationDetail detail = detail("pending_initial", "新品准入");
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(detail);

            when(jdbcTemplate.update(
                    contains("UPDATE pending_product_application"),
                    eq("rejected"), eq("不符合要求"), eq("不符合要求"), eq("APP001")
            )).thenReturn(1);

            when(jdbcTemplate.queryForObject(
                    contains("SELECT application_id FROM pending_product_application"),
                    eq(Long.class), eq("APP001")
            )).thenReturn(5L);

            when(jdbcTemplate.update(
                    contains("INSERT INTO audit_log"),
                    anyString(), any(), anyString(), anyString()
            )).thenReturn(1);

            // Act
            Map<String, Object> result = service.processAction("APP001", action("reject", "不符合要求"));

            // Assert
            assertThat(result.get("status")).isEqualTo("rejected");
        }

        @Test
        @DisplayName("驳回不填写意见抛出异常")
        void should_throw_when_reject_without_opinion() {
            PendingProductApplicationDetail detail = detail("pending_initial", "新品准入");
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(detail);

            assertThatThrownBy(() -> service.processAction("APP001", action("reject", null)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("驳回必须填写审批意见");
        }

        @Test
        @DisplayName("退回：状态变为 returned，必须填写退回原因")
        void should_return_application_when_action_is_return() {
            PendingProductApplicationDetail detail = detail("pending_initial", "新品准入");
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(detail);

            when(jdbcTemplate.update(
                    contains("UPDATE pending_product_application"),
                    eq("returned"), eq("需要修改"), eq("需要修改"), eq("APP001")
            )).thenReturn(1);

            when(jdbcTemplate.queryForObject(
                    contains("SELECT application_id FROM pending_product_application"),
                    eq(Long.class), eq("APP001")
            )).thenReturn(5L);

            when(jdbcTemplate.update(
                    contains("INSERT INTO audit_log"),
                    anyString(), any(), anyString(), anyString()
            )).thenReturn(1);

            Map<String, Object> result = service.processAction("APP001", action("return", "需要修改"));

            assertThat(result.get("status")).isEqualTo("returned");
        }

        @Test
        @DisplayName("退回不填写意见抛出异常")
        void should_throw_when_return_without_opinion() {
            PendingProductApplicationDetail detail = detail("pending_initial", "新品准入");
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(detail);

            assertThatThrownBy(() -> service.processAction("APP001", action("return", null)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("退回修改必须填写退回原因");
        }

        @Test
        @DisplayName("初审通过：状态变为 pending_final")
        void should_initial_approve_when_action_is_approve_and_status_pending_initial() {
            PendingProductApplicationDetail detail = detail("pending_initial", "新品准入");
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(detail);

            when(jdbcTemplate.update(
                    contains("UPDATE pending_product_application"),
                    eq("pending_final"), isNull(), eq("APP001")
            )).thenReturn(1);

            when(jdbcTemplate.queryForObject(
                    contains("SELECT application_id FROM pending_product_application"),
                    eq(Long.class), eq("APP001")
            )).thenReturn(5L);

            when(jdbcTemplate.update(
                    contains("INSERT INTO audit_log"),
                    anyString(), any(), anyString(), anyString()
            )).thenReturn(1);

            Map<String, Object> result = service.processAction("APP001", action("approve", null));

            assertThat(result.get("status")).isEqualTo("pending_final");
            verify(jdbcTemplate).update(
                    contains("INSERT INTO pending_product_approval_action"),
                    any(Object[].class));
        }

        @Test
        @DisplayName("按审批流配置推进：第二级通过后进入第三级")
        void should_move_to_next_configured_step_instead_of_hardcoded_final_status() {
            PendingProductApplicationDetail detail = detail("pending_step_2", "新品准入");
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(detail);
            when(jdbcTemplate.queryForList(
                    contains("FROM approval_flow af"),
                    eq("pending-product-catalog"),
                    eq("initial-review")
            )).thenReturn(List.of(Map.of("flowId", 88L, "stepCount", 3L)));
            when(jdbcTemplate.queryForList(
                    contains("FROM approval_flow_step"),
                    eq(88L)
            )).thenReturn(List.of(
                    Map.of("stepOrder", 1, "stepName", "设备科审批"),
                    Map.of("stepOrder", 2, "stepName", "财务审批"),
                    Map.of("stepOrder", 3, "stepName", "院领导审批")
            ));
            when(jdbcTemplate.update(
                    contains("UPDATE pending_product_application"),
                    eq("pending_step_3"), isNull(), eq("APP001")
            )).thenReturn(1);
            when(jdbcTemplate.queryForObject(
                    contains("SELECT application_id FROM pending_product_application"),
                    eq(Long.class), eq("APP001")
            )).thenReturn(5L);
            when(jdbcTemplate.update(
                    contains("INSERT INTO audit_log"),
                    anyString(), any(), anyString(), anyString()
            )).thenReturn(1);

            Map<String, Object> result = service.processAction("APP001", action("approve", null));

            assertThat(result.get("status")).isEqualTo("pending_step_3");
        }

        @Test
        @DisplayName("当前节点未达到最少审批人数时保留在当前节点")
        void should_stay_on_current_step_until_min_approvals_is_reached() {
            PendingProductApplicationDetail detail = detail("pending_step_1", "新品准入");
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(detail);
            when(jdbcTemplate.queryForList(
                    contains("FROM approval_flow af"),
                    eq("pending-product-catalog"),
                    eq("initial-review")
            )).thenReturn(List.of(Map.of("flowId", 88L, "stepCount", 2L)));
            when(jdbcTemplate.queryForList(contains("FROM approval_flow_step"), eq(88L)))
                    .thenReturn(List.of(
                            Map.of("stepOrder", 1, "stepName", "设备科审批", "minApprovals", 2),
                            Map.of("stepOrder", 2, "stepName", "采购科审批", "minApprovals", 1)
                    ));
            when(jdbcTemplate.queryForObject(
                    contains("action = 'approve'"), eq(Integer.class), any(Object[].class)
            )).thenReturn(0);
            when(jdbcTemplate.queryForObject(
                    contains("SELECT submit_by"), eq(Long.class), eq("APP001")
            )).thenReturn(5L);
            when(jdbcTemplate.update(contains("INSERT INTO audit_log"), anyString(), any(), anyString(), anyString()))
                    .thenReturn(1);

            Map<String, Object> result = service.processAction("APP001", action("approve", "同意"));

            assertThat(result.get("status")).isEqualTo("pending_step_1");
            verify(jdbcTemplate, never()).update(
                    argThat(sql -> sql.contains("UPDATE pending_product_application") && sql.contains("approval_status")),
                    any(Object[].class));
            verify(jdbcTemplate).update(contains("INSERT INTO pending_product_approval_action"), any(Object[].class));
        }

        @Test
        @DisplayName("终审通过：状态变为 approved，同步到商品目录")
        void should_final_approve_and_sync_to_catalog() {
            when(jdbcTemplate.queryForList(contains("application_type AS applicationType,product_code"), eq("APP001")))
                    .thenReturn(List.of(Map.of("applicationType","新品准入","productCode","P001",
                            "registrationNo","注册证001","registrationExpiry","2099-12-31",
                            "manufacturerId",2L,"supplierId",1L)));
            PendingProductApplicationDetail detail = detail("pending_final", "新品准入");
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(detail);

            // processAction update
            when(jdbcTemplate.update(
                    contains("UPDATE pending_product_application"),
                    eq("approved"), isNull(), isNull(), eq(1), any(), isNull(), eq("APP001")
            )).thenReturn(1);

            // syncToHospitalCatalog -> ensureCategory
            when(jdbcTemplate.queryForList(
                    contains("FROM product_category"),
                    eq(Long.class), eq("未分类"))
            ).thenReturn(List.of(99L));

            // syncToHospitalCatalog -> INSERT INTO product ... ON DUPLICATE KEY
            when(jdbcTemplate.update(
                    contains("INSERT INTO product"),
                    eq(99L), eq("APP001")
            )).thenReturn(1);

            // writeAudit -> get application_id
            when(jdbcTemplate.queryForObject(
                    contains("SELECT application_id FROM pending_product_application"),
                    eq(Long.class), eq("APP001")
            )).thenReturn(5L);

            // writeAudit -> INSERT INTO audit_log
            when(jdbcTemplate.update(
                    contains("INSERT INTO audit_log"),
                    anyString(), any(), anyString(), anyString()
            )).thenReturn(1);

            Map<String, Object> result = service.processAction("APP001", action("approve", null));

            assertThat(result.get("status")).isEqualTo("approved");
        }

        @Test
        void priceApprovalOnlyWritesPrices() {
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(detail("pending_final", "价格调整"));
            when(jdbcTemplate.update(contains("UPDATE product p JOIN pending_product_application"), eq("APP001")))
                    .thenReturn(1);

            assertThat(service.processAction("APP001", action("approve", null)).get("status")).isEqualTo("approved");
            verify(jdbcTemplate).update(contains("SET p.purchase_price = a.purchase_price, p.retail_price = a.retail_price WHERE"), eq("APP001"));
            verify(jdbcTemplate, never()).update(contains("INSERT INTO product ("), any(Object[].class));
        }

        @Test
        @DisplayName("终审通过（启用申请）：只更新目录状态")
        void should_enable_product_without_synchronizing_catalog_fields() {
            var enableDetail = spy(detail("pending_final", "信息变更"));
            doReturn(true).when(enableDetail).enableOnly();
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(enableDetail);
            when(jdbcTemplate.queryForMap(contains("SELECT supplier_id,manufacturer_id"), anyString()))
                    .thenReturn(Map.of("supplier_id",1L,"manufacturer_id",2L,"registration_no","注册证001",
                            "registration_expire_date","2099-12-31"));
            when(jdbcTemplate.update(contains("SET p.status = 1"), eq("APP001"))).thenReturn(1);

            assertThat(service.processAction("APP001", action("approve", null))).containsEntry("status", "approved");
            verify(jdbcTemplate).update(contains("SET p.status = 1"), eq("APP001"));
            verify(jdbcTemplate, never()).update(contains("ON DUPLICATE KEY UPDATE product_name"), any(Object[].class));
        }

        @ParameterizedTest
        @CsvSource({"停用申请,false","信息变更,true"})
        void stopPreventsApprovalOfPreviouslySubmittedStatusChange(String type, boolean enableOnly) {
            var pending = spy(detail("pending_final", type));
            doReturn(enableOnly).when(pending).enableOnly();
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001"))).thenReturn(pending);
            when(jdbcTemplate.queryForList(contains("SELECT purchase_stopped_at FROM product"), eq("P001")))
                    .thenReturn(List.of(Map.of("purchase_stopped_at", "2026-12-01")));

            assertThatThrownBy(() -> service.processAction("APP001", action("approve", null)))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("已停采");
            verify(jdbcTemplate, never()).update(contains("UPDATE pending_product_application"), any(Object[].class));
            verify(jdbcTemplate, never()).update(contains("UPDATE product p"), any(Object[].class));
        }

        @Test
        @DisplayName("终审通过（停用申请）：禁用商品到目录")
        void should_disable_product_when_final_approve_disable_application() {
            PendingProductApplicationDetail detail = detail("pending_final", "停用申请");
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(detail);

            // processAction update (停用申请 final approve)
            when(jdbcTemplate.update(
                    contains("UPDATE pending_product_application"),
                    eq("approved"), isNull(), isNull(), eq(1), any(), isNull(), eq("APP001")
            )).thenReturn(1);

            // disableHospitalCatalogProduct
            when(jdbcTemplate.update(
                    contains("SET p.status = 0"),
                    eq("APP001")
            )).thenReturn(1);

            // writeAudit -> get application_id
            when(jdbcTemplate.queryForObject(
                    contains("SELECT application_id FROM pending_product_application"),
                    eq(Long.class), eq("APP001")
            )).thenReturn(5L);

            // writeAudit -> INSERT INTO audit_log
            when(jdbcTemplate.update(
                    contains("INSERT INTO audit_log"),
                    anyString(), any(), anyString(), anyString()
            )).thenReturn(1);

            Map<String, Object> result = service.processAction("APP001", action("approve", null));

            assertThat(result.get("status")).isEqualTo("approved");
        }

        @Test
        @DisplayName("已结束的审批单不能继续审批")
        void should_throw_when_application_already_closed() {
            PendingProductApplicationDetail detail = detail("approved", "新品准入");
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(detail);

            assertThatThrownBy(() -> service.processAction("APP001", action("approve", null)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("已结束");
        }

        @Test
        @DisplayName("无效审批动作抛出异常")
        void should_throw_when_action_is_invalid() {
            PendingProductApplicationDetail detail = detail("pending_initial", "新品准入");
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(detail);

            assertThatThrownBy(() -> service.processAction("APP001", action("invalid_action", null)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("审批动作不正确");
        }
    }

    // ======================== resubmitApplication ========================

    @Nested
    @DisplayName("重新提交 resubmitApplication()")
    class ResubmitApplicationTest {

        @Test
        @DisplayName("退回状态可重新提交")
        void should_resubmit_when_status_is_returned() {
            PendingProductApplicationDetail detail = detail("returned", "新品准入");

            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(detail);
            when(jdbcTemplate.queryForList(
                    contains("manufacturer_id FROM manufacturer"),
                    eq(Long.class), any(Object[].class))
            ).thenReturn(List.of(10L));
            when(jdbcTemplate.queryForList(
                    contains("supplier_id FROM supplier"),
                    eq(Long.class), any(Object[].class))
            ).thenReturn(List.of(20L));
            when(jdbcTemplate.queryForList(
                    contains("FROM product_category"),
                    eq(Long.class), any(Object[].class))
            ).thenReturn(List.of(30L));

            when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);

            Map<String, Object> result = service.resubmitApplication("APP001", validApplicationRequest());

            assertThat(result.get("status")).isEqualTo("pending_initial");
            assertThat(result.get("applicationNo")).isEqualTo("APP001");
        }

        @Test
        @DisplayName("非退回状态不能重新提交")
        void should_throw_when_status_not_returned() {
            PendingProductApplicationDetail detail = detail("pending_initial", "新品准入");

            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(detail);

            assertThatThrownBy(() -> service.resubmitApplication("APP001", validApplicationRequest()))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("只有退回修改状态的审批单可以重新提交");
        }
    }

    // ======================== batchProcessAction ========================

    @Nested
    @DisplayName("批量审批 batchProcessAction()")
    class BatchProcessActionTest {

        private PendingProductApprovalActionRequest action(String action, String opinion) {
            return new PendingProductApprovalActionRequest(action, opinion);
        }

        private PendingProductApplicationDetail pendingInitialDetail() {
            return detail("pending_initial", "新品准入");
        }

        /** Stub all dependencies needed for processAction("approve") on one application. */
        private void stubSingleApprove(String applicationNo) {
            when(jdbcTemplate.queryForObject(
                    contains("SELECT application_id FROM pending_product_application"),
                    eq(Long.class), eq(applicationNo)
            )).thenReturn(1L);

            when(jdbcTemplate.update(
                    contains("INSERT INTO audit_log"),
                    anyString(), anyString(), anyString(), anyString()
            )).thenReturn(1);
        }

        @Test
        @DisplayName("批量通过：全部成功")
        void should_approve_all_when_all_valid() {
            // Arrange
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(pendingInitialDetail());
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP002")))
                    .thenReturn(pendingInitialDetail());

            when(jdbcTemplate.update(
                    contains("UPDATE pending_product_application"),
                    eq("pending_final"), isNull(), eq("APP001")
            )).thenReturn(1);
            when(jdbcTemplate.update(
                    contains("UPDATE pending_product_application"),
                    eq("pending_final"), isNull(), eq("APP002")
            )).thenReturn(1);

            stubSingleApprove("APP001");
            stubSingleApprove("APP002");

            // Act
            Map<String, Object> result = service.batchProcessAction(
                    List.of("APP001", "APP002"),
                    action("approve", null)
            );

            // Assert
            assertThat(result.get("successCount")).isEqualTo(2);
            assertThat(result.get("failCount")).isEqualTo(0);
        }

        @Test
        @DisplayName("批量操作：部分失败时成功计数正确")
        void should_partially_succeed_when_some_fail() {
            // Arrange — APP003 does not exist (queryForObject throws)
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(pendingInitialDetail());
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP002")))
                    .thenReturn(pendingInitialDetail());
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP003")))
                    .thenThrow(new IllegalArgumentException("申请单不存在"));

            when(jdbcTemplate.update(
                    contains("UPDATE pending_product_application"),
                    eq("pending_final"), isNull(), eq("APP001")
            )).thenReturn(1);
            when(jdbcTemplate.update(
                    contains("UPDATE pending_product_application"),
                    eq("pending_final"), isNull(), eq("APP002")
            )).thenReturn(1);

            stubSingleApprove("APP001");
            stubSingleApprove("APP002");

            // Act
            Map<String, Object> result = service.batchProcessAction(
                    List.of("APP001", "APP002", "APP003"),
                    action("approve", null)
            );

            // Assert
            assertThat(result.get("successCount")).isEqualTo(2);
            assertThat(result.get("failCount")).isEqualTo(1);
            assertThat(result).containsEntry("failedNos", List.of("APP003"));
        }

        @Test
        @DisplayName("批量操作：全部失败")
        void should_all_fail_when_none_valid() {
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), anyString()))
                    .thenThrow(new IllegalArgumentException("申请单不存在"));

            Map<String, Object> result = service.batchProcessAction(
                    List.of("APP001", "APP002"),
                    action("approve", null)
            );

            assertThat(result.get("successCount")).isEqualTo(0);
            assertThat(result.get("failCount")).isEqualTo(2);
        }

        @Test
        @DisplayName("批量操作：空列表返回 0")
        void should_return_zero_when_empty_list() {
            Map<String, Object> result = service.batchProcessAction(
                    List.of(),
                    action("approve", null)
            );

            assertThat(result.get("successCount")).isEqualTo(0);
            assertThat(result.get("failCount")).isEqualTo(0);
        }

        @Test
        @DisplayName("批量操作：单条审批")
        void should_approve_single_item() {
            when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class), eq("APP001")))
                    .thenReturn(pendingInitialDetail());

            when(jdbcTemplate.update(
                    contains("UPDATE pending_product_application"),
                    eq("pending_final"), isNull(), eq("APP001")
            )).thenReturn(1);

            stubSingleApprove("APP001");

            Map<String, Object> result = service.batchProcessAction(
                    List.of("APP001"),
                    action("approve", null)
            );

            assertThat(result.get("successCount")).isEqualTo(1);
            assertThat(result.get("failCount")).isEqualTo(0);
        }
    }
}
