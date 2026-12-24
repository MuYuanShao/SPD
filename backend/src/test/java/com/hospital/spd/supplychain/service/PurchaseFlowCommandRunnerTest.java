package com.hospital.spd.supplychain.service;

import com.hospital.spd.supplychain.PurchaseOrderActionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PurchaseFlowCommandRunnerTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    private PurchaseFlowCommandRunner runner;

    @BeforeEach
    void setUp() {
        runner = new PurchaseFlowCommandRunner(jdbcTemplate, com.hospital.spd.common.OperatorContext::system);
    }

    @Test
    void orderActionUpdatesStatusAndWritesTrackingAndAudit() {
        when(jdbcTemplate.queryForMap(anyString(), eq("CG001"))).thenReturn(Map.of(
                "orderId", 100L,
                "orderStatus", "pending_approval",
                "orderQuantity", BigDecimal.TEN,
                "receivedQuantity", BigDecimal.ZERO
        ));
        when(jdbcTemplate.queryForMap(contains("FROM purchase_order_item"), eq(100L))).thenReturn(Map.of(
                "orderQuantity", BigDecimal.TEN, "receivedQuantity", BigDecimal.ZERO));
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);

        Map<String, Object> result = runner.runOrderAction("CG001", new PurchaseOrderActionRequest("approve", "同意"));

        assertThat(result).containsEntry("orderNo", "CG001").containsEntry("status", "approved");
        verify(jdbcTemplate).update(contains("UPDATE purchase_order"), eq("approved"), eq("approved"), eq(1L),
                eq("approved"), eq("approved"), eq("approved"), eq("approved"), eq("同意"), eq("CG001"),
                eq("pending_approval"));
        verify(jdbcTemplate).update(contains("INSERT INTO purchase_order_tracking"), eq(100L), eq("approve"), eq("approved"), eq("同意"));
        verify(jdbcTemplate).update(contains("INSERT INTO audit_log"), eq("system"), eq("approve"), eq("purchase_order"), eq(100L), eq("CG001"),
                eq("127.0.0.1"), eq("同意"));
    }

    @Test
    void demandActionUpdatesApprovedQuantityOnlyWhenApproved() {
        when(jdbcTemplate.queryForList(anyString(), eq("XQ001"))).thenReturn(List.of(Map.of(
                "demandId", 10L,
                "demandStatus", "pending_review"
        )));
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);

        Map<String, Object> result = runner.runDemandAction("XQ001", new PurchaseOrderActionRequest("approve", null));

        assertThat(result).containsEntry("demandNo", "XQ001").containsEntry("status", "approved");
        verify(jdbcTemplate).update(contains("UPDATE purchase_demand"), eq("approved"), eq("approved"), eq("approved"),
                eq(1L), eq("XQ001"), eq("pending_review"));
    }

    @Test
    void demandActionRejectsMissingDemand() {
        when(jdbcTemplate.queryForList(anyString(), eq("XQ404"))).thenReturn(List.of());

        assertThatThrownBy(() -> runner.runDemandAction("XQ404", new PurchaseOrderActionRequest("approve", null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("purchase demand not found");
    }

    @Test
    void draftCannotCollectApprovalVotesBeforeSubmission() {
        var approvals = org.mockito.Mockito.mock(com.hospital.spd.system.service.ApprovalFlowGuard.class);
        var subject = new PurchaseFlowCommandRunner(jdbcTemplate, com.hospital.spd.common.OperatorContext::system,
                approvals);
        when(jdbcTemplate.queryForMap(anyString(), eq("CG-DRAFT"))).thenReturn(Map.of(
                "orderId", 1L, "orderStatus", "draft", "orderQuantity", BigDecimal.TEN, "receivedQuantity", BigDecimal.ZERO));
        when(jdbcTemplate.queryForMap(contains("FROM purchase_order_item"), eq(1L))).thenReturn(Map.of(
                "orderQuantity", BigDecimal.TEN, "receivedQuantity", BigDecimal.ZERO));
        assertThatThrownBy(() -> subject.runOrderAction("CG-DRAFT", new PurchaseOrderActionRequest("approve", null)))
                .isInstanceOf(IllegalArgumentException.class);
        org.mockito.Mockito.verifyNoInteractions(approvals);
        org.mockito.Mockito.verify(jdbcTemplate, org.mockito.Mockito.never()).update(anyString(), any(Object[].class));
    }

    @Test
    void onlyFinalDemandApprovalTransitionsStatus() {
        var approvals = org.mockito.Mockito.mock(com.hospital.spd.system.service.ApprovalFlowGuard.class);
        var subject = new PurchaseFlowCommandRunner(jdbcTemplate, com.hospital.spd.common.OperatorContext::system, approvals);
        when(jdbcTemplate.queryForList(anyString(), eq("XQ-FINAL"))).thenReturn(List.of(
                Map.of("demandId", 1L, "demandStatus", "pending_review", "deptId", 2L, "createBy", 3L)));
        when(approvals.recordDecision("purchase-management", "demand-review", "XQ-FINAL", 2L, 3L, true))
                .thenReturn(false, true);

        assertThat(subject.runDemandAction("XQ-FINAL", new PurchaseOrderActionRequest("approve", null)))
                .containsEntry("status", "pending_review");
        verify(jdbcTemplate, org.mockito.Mockito.never()).update(contains("UPDATE purchase_demand"), any(Object[].class));
        assertThat(subject.runDemandAction("XQ-FINAL", new PurchaseOrderActionRequest("approve", null)))
                .containsEntry("status", "approved");
        verify(jdbcTemplate).update(contains("UPDATE purchase_demand"), eq("approved"), eq("approved"),
                eq("approved"), eq(1L), eq("XQ-FINAL"), eq("pending_review"));
    }

    @Test
    void orderApprovalUsesOrderOwningDepartment() {
        var approvals = org.mockito.Mockito.mock(com.hospital.spd.system.service.ApprovalFlowGuard.class);
        var subject = new PurchaseFlowCommandRunner(jdbcTemplate, com.hospital.spd.common.OperatorContext::system, approvals);
        when(jdbcTemplate.queryForMap(anyString(), eq("CG-DEPT"))).thenReturn(Map.of(
                "orderId", 100L, "orderStatus", "pending_approval",
                "orderQuantity", BigDecimal.TEN, "receivedQuantity", BigDecimal.ZERO,
                "createBy", 7L, "deptId", 9L));
        when(jdbcTemplate.queryForMap(contains("FROM purchase_order_item"), eq(100L))).thenReturn(Map.of(
                "orderQuantity", BigDecimal.TEN, "receivedQuantity", BigDecimal.ZERO));
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);
        when(approvals.recordDecision("purchase-management", "order-approval", "CG-DEPT", 9L, 7L, true))
                .thenReturn(true);

        assertThat(subject.runOrderAction("CG-DEPT", new PurchaseOrderActionRequest("approve", "同意")))
                .containsEntry("status", "approved");
        verify(approvals).recordDecision("purchase-management", "order-approval", "CG-DEPT", 9L, 7L, true);
    }

    @Test
    void voidRejectsOrderWithReceivedQuantity() {
        when(jdbcTemplate.queryForMap(anyString(), eq("CG-RECEIVED"))).thenReturn(Map.of(
                "orderId", 100L, "orderStatus", "approved"));
        when(jdbcTemplate.queryForMap(contains("FROM purchase_order_item"), eq(100L))).thenReturn(Map.of(
                "orderQuantity", BigDecimal.TEN, "receivedQuantity", BigDecimal.ONE));

        assertThatThrownBy(() -> runner.runOrderAction("CG-RECEIVED",
                new PurchaseOrderActionRequest("void", "采购取消")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已产生收货");
        verify(jdbcTemplate, org.mockito.Mockito.never()).update(anyString(), any(Object[].class));
    }

    @Test
    void voidRejectsOrderWithPendingReceivingOrder() {
        when(jdbcTemplate.queryForMap(anyString(), eq("CG-DRAFT-RECEIVING"))).thenReturn(Map.of(
                "orderId", 100L, "orderStatus", "approved"));
        when(jdbcTemplate.queryForMap(contains("FROM purchase_order_item"), eq(100L))).thenReturn(Map.of(
                "orderQuantity", BigDecimal.TEN, "receivedQuantity", BigDecimal.ZERO));
        when(jdbcTemplate.queryForList(contains("FROM receiving_order"), eq(100L)))
                .thenReturn(List.of(Map.of("receivingStatus", "draft")));

        assertThatThrownBy(() -> runner.runOrderAction("CG-DRAFT-RECEIVING",
                new PurchaseOrderActionRequest("void", "采购取消")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("待验收收货单");
        verify(jdbcTemplate, org.mockito.Mockito.never()).update(anyString(), any(Object[].class));
    }

    @Test
    void voidAllowsApprovedOrderWithoutReceiving() {
        when(jdbcTemplate.queryForMap(anyString(), eq("CG-VOID"))).thenReturn(Map.of(
                "orderId", 100L, "orderStatus", "approved"));
        when(jdbcTemplate.queryForMap(contains("FROM purchase_order_item"), eq(100L))).thenReturn(Map.of(
                "orderQuantity", BigDecimal.TEN, "receivedQuantity", BigDecimal.ZERO));
        when(jdbcTemplate.queryForList(contains("FROM receiving_order"), eq(100L))).thenReturn(List.of());
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);

        Map<String, Object> result = runner.runOrderAction("CG-VOID",
                new PurchaseOrderActionRequest("void", "采购取消"));

        assertThat(result).containsEntry("orderNo", "CG-VOID").containsEntry("status", "voided");
        verify(jdbcTemplate).update(contains("UPDATE purchase_order"), eq("voided"), eq("voided"), eq(1L),
                eq("voided"), eq("voided"), eq("voided"), eq("voided"), eq("采购取消"), eq("CG-VOID"),
                eq("approved"));
    }
}
