package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.specialty.service.QuotaPackageTraceFlowService;
import com.hospital.spd.specialty.service.HighValueTraceFlowService;
import com.hospital.spd.supplychain.SupplyChainSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.jdbc.support.GeneratedKeyHolder;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OperationalDeliveryModuleTest {

    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private SupplyChainSupport support;
    @Mock
    private QuotaPackageTraceFlowService quotaPackageTraceFlowService;
    @Mock
    private HighValueTraceFlowService highValueTraceFlowService;
    @Mock
    private DepartmentRequisitionAccessService accessService;

    private OperationalDeliveryModule module;

    @BeforeEach
    void setUp() {
        module = new OperationalDeliveryModule(jdbcTemplate, support, quotaPackageTraceFlowService);
    }

    @Test
    void signedReceiptAcceptsReorderedLabelsButRejectsChangedSubset() {
        Map<String, Object> original = Map.of("operationId", "K", "labelNos", List.of("A", "B"));
        when(jdbcTemplate.queryForMap(contains("FROM spd_delivery_order WHERE delivery_no = ?"), eq("PS001")))
                .thenReturn(Map.of("deliveryId", 10L, "status", "signed", "signedQuantity", BigDecimal.TEN,
                        "signOperationId", "K", "signPayloadHash", OperationalDeliveryModule.signDigest(original)));
        assertThat(module.signDelivery("PS001", Map.of("operationId", "K", "labelNos", List.of("B", "A"))))
                .containsEntry("signedQuantity", BigDecimal.TEN);
        assertThatThrownBy(() -> module.signDelivery("PS001", Map.of("operationId", "K", "labelNos", List.of("A", "C"))))
                .isInstanceOf(OperationalDeliveryModule.SignConflict.class);
        org.mockito.Mockito.verifyNoInteractions(support);
    }

    @Test
    void emptyOrMismatchedSelectionNeverMeansSignAll() {
        assertThatThrownBy(() -> OperationalDeliveryModule.validateSignSelection(
                Map.of("labelNos", List.of()), true, false)).hasMessageContaining("清单");
        assertThatThrownBy(() -> OperationalDeliveryModule.validateSignSelection(
                Map.of("uniqueCodes", List.of(" ")), false, true)).hasMessageContaining("清单");
        assertThatThrownBy(() -> OperationalDeliveryModule.validateSignSelection(
                Map.of("signedQuantity", 2), true, false)).hasMessageContaining("类型");
        assertThatThrownBy(() -> OperationalDeliveryModule.validateSignSelection(
                Map.of(), false, false)).hasMessageContaining("明确");
        OperationalDeliveryModule.validateSignSelection(Map.of("signMode", "all"), true, false);
    }

    @Test
    void bindsHighValueCodesAtPickingAndKeepsPartialRequisitionOpen() throws Exception {
        module = new OperationalDeliveryModule(jdbcTemplate, support, highValueTraceFlowService,
                quotaPackageTraceFlowService, accessService);
        when(jdbcTemplate.queryForList(contains("SELECT dr.source_warehouse_id"), eq("SL001")))
                .thenReturn(List.of(Map.of("sourceWarehouseId", 30L, "destinationWarehouseId", 20L, "deptId", 10L)));
        when(support.reserveSpecificBatch(anyLong(), anyLong(), anyLong(), any(BigDecimal.class)))
                .thenReturn(new SupplyChainSupport.InventoryReservation(1L, 200L, BigDecimal.ONE, BigDecimal.TEN));
        when(jdbcTemplate.queryForMap(contains("FROM department_requisition dr"), eq(7L)))
                .thenReturn(Map.ofEntries(
                        Map.entry("requisitionId", 90L), Map.entry("requisitionNo", "SL001"),
                        Map.entry("deptId", 10L), Map.entry("sourceWarehouseId", 30L),
                        Map.entry("deptName", "Surgery"), Map.entry("sourceWarehouseName", "Central"),
                        Map.entry("itemId", 7L), Map.entry("productId", 100L),
                        Map.entry("quantity", BigDecimal.valueOf(3)), Map.entry("itemType", "high_value"),
                        Map.entry("productCode", "HV001"), Map.entry("productName", "Implant")));
        when(jdbcTemplate.queryForObject(contains("SELECT ("), eq(BigDecimal.class), eq(7L), eq(7L), eq(7L)))
                .thenReturn(BigDecimal.ONE);
        var unit = new HighValueTraceFlowService.TraceUnit(501L, "UDI-501", 601L);
        when(highValueTraceFlowService.requireUnitsByIds(List.of(501L), 100L, 30L, List.of("in_stock")))
                .thenReturn(List.of(unit));
        when(support.nextNo(DocumentKind.DELIVERY_ORDER)).thenReturn("PS001");
        mockGeneratedKey(700L);
        when(jdbcTemplate.queryForObject(contains("SUM(GREATEST"), eq(BigDecimal.class), eq(90L)))
                .thenReturn(BigDecimal.ONE);

        Map<String, Object> result = module.confirmHighValuePicking(7L, List.of(501L));

        assertThat(result).containsEntry("deliveryNo", "PS001")
                .containsEntry("remainingQuantity", BigDecimal.ONE);
        verify(highValueTraceFlowService).bindRequisition(90L, 7L, List.of(unit), "SL001", "Surgery");
        verify(highValueTraceFlowService).bindDelivery(700L, List.of(unit), "PS001", "Surgery");
        verify(jdbcTemplate).update(contains("SET picked_quantity = picked_quantity + ?"), eq(BigDecimal.ONE), eq(7L));
        verify(jdbcTemplate).update(contains("UPDATE department_requisition"), eq("partial_picked"), eq(90L));
        verify(support).writeAudit(eq("department_requisition"), eq("pick_high_value"), eq(90L), eq("SL001"),
                contains("PS001"));
    }

    @Test
    void rejectsHighValueOverPickingBeforeCodesOrDeliveryAreWritten() {
        module = new OperationalDeliveryModule(jdbcTemplate, support, highValueTraceFlowService,
                quotaPackageTraceFlowService, accessService);
        when(jdbcTemplate.queryForList(contains("SELECT dr.source_warehouse_id"), eq("SL001")))
                .thenReturn(List.of(Map.of("sourceWarehouseId", 30L, "destinationWarehouseId", 20L, "deptId", 10L)));
        when(jdbcTemplate.queryForMap(contains("FROM department_requisition dr"), eq(7L)))
                .thenReturn(Map.ofEntries(
                        Map.entry("requisitionId", 90L), Map.entry("requisitionNo", "SL001"),
                        Map.entry("deptId", 10L), Map.entry("sourceWarehouseId", 30L),
                        Map.entry("deptName", "Surgery"), Map.entry("sourceWarehouseName", "Central"),
                        Map.entry("itemId", 7L), Map.entry("productId", 100L),
                        Map.entry("quantity", BigDecimal.valueOf(2)), Map.entry("itemType", "high_value"),
                        Map.entry("productCode", "HV001"), Map.entry("productName", "Implant")));
        when(jdbcTemplate.queryForObject(contains("SELECT ("), eq(BigDecimal.class), eq(7L), eq(7L), eq(7L)))
                .thenReturn(BigDecimal.ONE);

        assertThatThrownBy(() -> module.confirmHighValuePicking(7L, List.of(501L, 502L)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("超过申领剩余数量");

        verifyNoInteractions(highValueTraceFlowService);
        verify(jdbcTemplate, never()).update(any(PreparedStatementCreator.class), any(KeyHolder.class));
    }

    @Test
    void rejectsLegacyDeliveryCreationWithoutWritingOrBindingAnyStock() {
        for (String requisition : List.of("PENDING", "REJECTED", "")) {
            assertThatThrownBy(() -> module.createDelivery(Map.of(
                    "requisitionNo", requisition, "deptName", "Surgery",
                    "warehouseName", "Central", "productCode", "HV001",
                    "uniqueCode", "UID001", "quantity", BigDecimal.ONE)))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("旧配送创建入口已停用");
        }
        verifyNoInteractions(jdbcTemplate, support, highValueTraceFlowService);
    }

    @Test
    void listsOnlyLooseBalancesWithProductDisplayFields() {
        when(jdbcTemplate.queryForList(contains("bal.location_id IS NULL"), any(Object[].class))).thenReturn(List.of(Map.of(
                "balanceId", 1L, "productName", "注射器", "availableQty", BigDecimal.TEN)));

        org.mockito.Mockito.doReturn(List.of()).when(jdbcTemplate).queryForList(contains("wave_no IS NOT NULL"), any(Object[].class));
        when(jdbcTemplate.queryForList(contains("SELECT dr.dept_id"), eq(Long.class), eq(4L))).thenReturn(List.of(3L));
        Map<String, Object> result = module.availableLooseStock(Map.of("itemId", "4", "warehouseName", "一级库"));

        assertThat((List<?>) result.get("rows")).hasSize(1);
        verify(jdbcTemplate).queryForList(argThat((String sql) -> sql.contains("bal.location_id IS NULL") && sql.contains("w.warehouse_id = (SELECT dr.source_warehouse_id")
                        && sql.contains("p.spec_model AS specModel")
                        && sql.contains("manufacturerName")
                        && sql.contains("ib.batch_unit_price AS unitPrice")),
                any(Object[].class));
    }

    @Test
    void picksOneQuotaPackageUsingItsBaseQuantity() {
        mockRoute();
        when(jdbcTemplate.queryForList(contains("FROM department_requisition dr"),
                eq("SL001"), eq(4L)))
                .thenReturn(List.of(Map.of(
                        "requisitionId", 3L,
                        "deptName", "Surgery",
                        "productId", 100L,
                        "quantity", BigDecimal.TEN, "itemType", "quota_package",
                        "quotaTemplateId", 15L, "quotaTemplateVersion", 1,
                        "quotaPackageQuantity", BigDecimal.TEN, "quotaPackageUnit", "包"
                )));
        when(jdbcTemplate.queryForList(contains("FROM quota_package_label qpl"),
                any(Object[].class)))
                .thenReturn(List.of(Map.ofEntries(
                        Map.entry("labelId", 8L), Map.entry("labelNo", "D001"), Map.entry("status", "available"),
                        Map.entry("warehouseId", 1L), Map.entry("productId", 100L), Map.entry("packageQuantity", BigDecimal.TEN),
                        Map.entry("productCode", "PC001"), Map.entry("productName", "Syringe"),
                        Map.entry("templateId", 15L), Map.entry("templateVersion", 1), Map.entry("packageUnit", "包"))));
        when(jdbcTemplate.queryForObject(contains("delivery_type = 'loose'"),
                eq(BigDecimal.class), eq(4L), eq(4L), eq(4L)))
                .thenReturn(BigDecimal.ZERO);
        when(support.nextNo(DocumentKind.DELIVERY_ORDER)).thenReturn("PS001");
        when(jdbcTemplate.update(any(PreparedStatementCreator.class), any(KeyHolder.class)))
                .thenAnswer(invocation -> {
                    KeyHolder keyHolder = invocation.getArgument(1);
                    keyHolder.getKeyList().add(Map.of("GENERATED_KEY", 9L));
                    return 1;
                });
        when(jdbcTemplate.queryForObject(contains("SELECT COALESCE(SUM(GREATEST"),
                eq(BigDecimal.class), eq(3L)))
                .thenReturn(BigDecimal.ZERO);

        Map<String, Object> result = module.confirmPicking(Map.of(
                "requisitionNo", "SL001",
                "itemId", 4L,
                "warehouseName", "Main Warehouse",
                "labelNos", List.of("D001")
        ));

        assertThat(result)
                .containsEntry("deliveryNo", "PS001")
                .containsEntry("labelCount", 1)
                .containsEntry("quantity", BigDecimal.TEN);
        verify(quotaPackageTraceFlowService).transitionLabel(eq(8L), eq("delivered"),
                eq("delivery_out"), anyString(), eq("PS001"), anyString(), eq("Surgery"), anyString(), eq(50));
    }

    @Test
    void aggregatesPickedQuotaPackagesByBaseQuantity() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());

        module.pickingRequisitions(Map.of());

        verify(jdbcTemplate).queryForList(argThat((String sql) ->
                sql.contains("SUM(package_quantity) AS picked_qty")));
    }

    @Test
    void pickingQueueFiltersByDepartmentAndApprovalDate() {
        module.pickingRequisitions(Map.of("deptCode", "DEP-1", "dateFrom", "2026-11-18", "dateTo", "2026-11-18"));

        verify(jdbcTemplate).queryForList(argThat(sql -> sql.contains("sd.dept_code = ?")
                        && sql.contains("dr.approve_time >= ? AND dr.approve_time < ?")
                        && sql.contains("ORDER BY dr.approve_time, dr.requisition_id, dri.item_id")
                        && sql.contains("AS requisitionCreatedAt") && sql.contains("AS partialPickingCompletedAt")
                        && sql.contains("AS sourceWarehouseName")),
                eq("DEP-1"), eq(java.time.LocalDateTime.of(2026, 11, 18, 0, 0)),
                eq(java.time.LocalDateTime.of(2026, 11, 19, 0, 0)));
    }

    @Test
    void signsDeliveryThroughInventoryMovementBeforeStatusUpdate() {
        mockPickedDelivery();
        mockRoute();
        mockLooseBatches();
        when(jdbcTemplate.update(contains("UPDATE spd_delivery_order SET status = 'signed'"), any(BigDecimal.class), eq(2L), anyString(), anyString(), eq("PS001")))
                .thenReturn(1);

        Map<String, Object> result = module.signDelivery("PS001");

        assertThat(result)
                .containsEntry("deliveryNo", "PS001")
                .containsEntry("status", "signed");
        verify(support).receiveAvailable(eq(2L), eq(100L), eq(200L), eq(BigDecimal.TEN),
                eq("delivery_sign_in"), eq("spd_delivery_order"), eq(10L), anyString());
        verify(support, never()).transferAvailableFifo(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void signsReservedLoosePartiallyAndReleasesRemainder() {
        mockPickedDelivery();
        mockRoute();
        when(jdbcTemplate.queryForList(contains("FROM spd_delivery_reservation"), eq(10L)))
                .thenReturn(List.of(
                        Map.of("reservationId", 1L, "balanceId", 501L, "batchId", 200L,
                                "warehouseId", 1L, "productId", 100L, "quantity", BigDecimal.valueOf(6)),
                        Map.of("reservationId", 2L, "balanceId", 502L, "batchId", 201L,
                                "warehouseId", 1L, "productId", 100L, "quantity", BigDecimal.valueOf(4))));
        when(jdbcTemplate.queryForMap(contains("FROM product WHERE product_code = ?"), eq("PC001")))
                .thenReturn(Map.of("productId", 100L));
        when(support.consumeLocked(eq(501L), eq(1L), eq(100L), eq(200L), eq(BigDecimal.valueOf(6)),
                anyString(), anyString(), eq(10L), anyString())).thenReturn(900L);
        when(jdbcTemplate.update(contains("signed_quantity"), eq(BigDecimal.valueOf(6)), eq(2L), anyString(), anyString(), eq("PS001")))
                .thenReturn(1);

        Map<String, Object> result = module.signDelivery("PS001", Map.of("signedQuantity", 6));

        assertThat(result).containsEntry("status", "signed")
                .containsEntry("signedQuantity", BigDecimal.valueOf(6));
        verify(support).consumeLocked(eq(501L), eq(1L), eq(100L), eq(200L), eq(BigDecimal.valueOf(6)),
                eq("delivery_loose_out"), eq("spd_delivery_order"), eq(10L), anyString());
        verify(support).receiveAvailable(eq(2L), eq(100L), eq(200L), eq(BigDecimal.valueOf(6)),
                eq("delivery_sign_in"), eq("spd_delivery_order"), eq(10L), anyString());
        verify(support, never()).releaseLockedToAvailable(eq(502L), eq(BigDecimal.valueOf(4)));
        verify(jdbcTemplate).update(contains("SET quantity=?, status='signed'"), eq(BigDecimal.valueOf(6)), eq(1L));
        verify(jdbcTemplate).update(contains("SET status='return_pending'"), eq(2L));
        verify(jdbcTemplate).update(contains("signed_quantity"), eq(BigDecimal.valueOf(6)), eq(2L), eq("delivery:PS001"), anyString(), eq("PS001"));
    }

    @Test
    void signsQuotaPackageIntoDepartmentInventoryBySourceBatch() {
        mockRoute();
        when(jdbcTemplate.queryForMap(contains("FROM spd_delivery_order WHERE delivery_no = ?"), eq("PS001")))
                .thenReturn(Map.of(
                        "deliveryId", 10L, "requisitionNo", "SL001",
                        "deliveryNo", "PS001",
                        "warehouseName", "Main Warehouse",
                        "deptName", "Surgery",
                        "productCode", "PC001",
                        "quantity", BigDecimal.TEN,
                        "status", "picked"
                ));
        when(jdbcTemplate.queryForObject(contains("SELECT COUNT(*) FROM spd_delivery_package_binding"),
                eq(Integer.class), eq(10L)))
                .thenReturn(1);
        when(jdbcTemplate.queryForObject(contains("SELECT COUNT(*) FROM spd_delivery_trace_code"),
                eq(Integer.class), eq(10L)))
                .thenReturn(0);
        when(jdbcTemplate.queryForList(contains("FROM spd_delivery_package_binding b"), eq(10L)))
                .thenReturn(List.of(Map.of(
                        "labelId", 8L,
                        "labelNo", "D001",
                        "packageQuantity", BigDecimal.TEN
                )));
        when(jdbcTemplate.queryForList(contains("JOIN quota_package_label_source"), eq(10L)))
                .thenReturn(List.of(Map.of(
                        "labelId", 8L,
                        "productId", 100L,
                        "batchId", 200L,
                        "sourceQty", BigDecimal.TEN, "traceCodeId", 88L
                )));
        org.mockito.Mockito.lenient().when(jdbcTemplate.update(contains("UPDATE spd_delivery_order SET status = 'signed'"), any(BigDecimal.class), eq(2L), anyString(), anyString(), eq("PS001")))
                .thenReturn(1);

        Map<String, Object> result = module.signDelivery("PS001");

        assertThat(result).containsEntry("status", "signed");
        verify(support).receiveAvailable(eq(2L), eq(100L), eq(200L), eq(BigDecimal.TEN),
                eq("quota_package_delivery_sign_in"), eq("spd_delivery_order"), eq(10L),
                eq("signed quota package received into department warehouse"));
        verify(jdbcTemplate).update(contains("UPDATE quota_package_label SET warehouse_id"), eq(2L), eq(8L));
        verify(quotaPackageTraceFlowService).completeSign(8L, "PS001");
    }

    @Test
    void signsSelectedQuotaPackageAndReturnsUnselectedToCenter() {
        module = new OperationalDeliveryModule(jdbcTemplate, support, highValueTraceFlowService,
                quotaPackageTraceFlowService, accessService);
        mockRoute();
        when(jdbcTemplate.queryForMap(contains("FROM spd_delivery_order WHERE delivery_no = ?"), eq("PS001")))
                .thenReturn(Map.of(
                        "deliveryId", 10L, "requisitionNo", "SL001", "deliveryNo", "PS001",
                        "warehouseName", "Main Warehouse", "deptName", "Surgery",
                        "productCode", "PC001", "quantity", BigDecimal.valueOf(20), "status", "picked"
                ));
        when(jdbcTemplate.queryForObject(contains("SELECT COUNT(*) FROM spd_delivery_package_binding"),
                eq(Integer.class), eq(10L))).thenReturn(2);
        when(jdbcTemplate.queryForObject(contains("SELECT COUNT(*) FROM spd_delivery_trace_code"),
                eq(Integer.class), eq(10L))).thenReturn(0);
        when(jdbcTemplate.queryForList(contains("FROM spd_delivery_package_binding b"), eq(10L)))
                .thenReturn(List.of(
                        Map.of("labelId", 8L, "labelNo", "D001", "packageQuantity", BigDecimal.TEN),
                        Map.of("labelId", 9L, "labelNo", "D002", "packageQuantity", BigDecimal.TEN)));
        when(jdbcTemplate.queryForObject(contains("FROM spd_delivery_package_binding b"),
                eq(Integer.class), anyLong(), anyLong(), anyLong())).thenReturn(0);
        when(jdbcTemplate.queryForList(contains("JOIN quota_package_label_source"), eq(10L)))
                .thenReturn(List.of(
                        Map.of("labelId", 8L, "productId", 100L, "batchId", 200L,
                                "sourceQty", BigDecimal.TEN, "traceCodeId", 88L),
                        Map.of("labelId", 9L, "productId", 100L, "batchId", 201L,
                                "sourceQty", BigDecimal.TEN, "traceCodeId", 89L)));
        when(jdbcTemplate.update(contains("SET status = 'return_pending'"), eq(9L))).thenReturn(1);
        when(jdbcTemplate.update(contains("SET returned = 1"), eq(10L), eq(9L))).thenReturn(1);
        when(jdbcTemplate.update(contains("signed_quantity"), eq(BigDecimal.TEN), eq(2L), anyString(), anyString(), eq("PS001")))
                .thenReturn(1);

        Map<String, Object> result = module.signDelivery("PS001", Map.of("labelNos", List.of("D001")));

        assertThat(result).containsEntry("signedQuantity", BigDecimal.TEN);
        verify(support).receiveAvailable(eq(2L), eq(100L), eq(200L), eq(BigDecimal.TEN),
                eq("quota_package_delivery_sign_in"), eq("spd_delivery_order"), eq(10L), anyString());
        verify(support, never()).receiveAvailable(eq(2L), eq(100L), eq(201L), any(), anyString(),
                anyString(), anyLong(), anyString());
        verify(jdbcTemplate).update(contains("SET returned = 1"), eq(10L), eq(9L));
        verify(quotaPackageTraceFlowService).transitionLabel(eq(9L), eq("return_pending"),
                eq("delivery_partial_return"), anyString(), eq("PS001"), any(), any(), anyString(), eq(55));
        verify(jdbcTemplate).update(contains("signed_quantity"), eq(BigDecimal.TEN), eq(2L), eq("delivery:PS001"), anyString(), eq("PS001"));
    }

    @Test
    void signsSelectedHighValueUnitAndReturnsUnselected() {
        module = new OperationalDeliveryModule(jdbcTemplate, support, highValueTraceFlowService,
                quotaPackageTraceFlowService, accessService);
        mockRoute();
        when(jdbcTemplate.queryForMap(contains("FROM spd_delivery_order WHERE delivery_no = ?"), eq("PS001")))
                .thenReturn(Map.of(
                        "deliveryId", 10L, "requisitionNo", "SL001", "deliveryNo", "PS001",
                        "warehouseName", "Main Warehouse", "deptName", "Surgery",
                        "productCode", "HV001", "quantity", BigDecimal.valueOf(2), "status", "picked"
                ));
        when(jdbcTemplate.queryForObject(contains("SELECT COUNT(*) FROM spd_delivery_package_binding"),
                eq(Integer.class), eq(10L))).thenReturn(0);
        when(jdbcTemplate.queryForObject(contains("SELECT COUNT(*) FROM spd_delivery_trace_code"),
                eq(Integer.class), eq(10L))).thenReturn(2);
        when(jdbcTemplate.queryForMap(contains("FROM product WHERE product_code = ?"), eq("HV001")))
                .thenReturn(Map.of("productId", 100L));
        when(jdbcTemplate.queryForList(contains("FROM spd_delivery_trace_code dtc"), eq(10L)))
                .thenReturn(List.of(
                        Map.of("traceCodeId", 501L, "uniqueCode", "U1"),
                        Map.of("traceCodeId", 502L, "uniqueCode", "U2")));
        when(highValueTraceFlowService.signDelivery(eq(10L), eq("PS001"), eq(100L), eq(1L), eq(2L),
                eq("Surgery"), eq("Surgery"), eq(List.of(501L)))).thenReturn(1);
        when(jdbcTemplate.update(contains("signed_quantity"), eq(BigDecimal.ONE), eq(2L), anyString(), anyString(), eq("PS001")))
                .thenReturn(1);

        Map<String, Object> result = module.signDelivery("PS001", Map.of("uniqueCodes", List.of("U1")));

        assertThat(result).containsEntry("signedQuantity", BigDecimal.ONE);
        verify(highValueTraceFlowService).returnPickedUnit(eq(10L), eq(502L), eq(1L), eq("PS001"), eq("Surgery"));
        verify(jdbcTemplate).update(contains("signed_quantity"), eq(BigDecimal.ONE), eq(2L), eq("delivery:PS001"), anyString(), eq("PS001"));
    }
    @Test
    void rejectsAlreadySignedDeliveryBeforeInventoryMovement() {
        when(jdbcTemplate.queryForMap(contains("FROM spd_delivery_order WHERE delivery_no = ?"), eq("PS001")))
                .thenReturn(Map.of("deliveryId", 10L, "deliveryNo", "PS001", "status", "signed"));

        assertThat(module.signDelivery("PS001")).containsEntry("status", "signed");
        verify(support, never()).transferAvailableFifo(anyLong(), anyLong(), anyLong(), any(), anyString(), anyLong(), anyString());
    }

    @Test
    void doesNotMarkSignedWhenInventoryMovementFails() {
        mockPickedDelivery();
        mockRoute();
        mockLooseBatches();
        when(support.receiveAvailable(anyLong(), anyLong(), anyLong(), any(BigDecimal.class),
                anyString(), anyString(), anyLong(), anyString()))
                .thenThrow(new IllegalArgumentException("可用库存不足"));

        assertThatThrownBy(() -> module.signDelivery("PS001"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("可用库存不足");
        verify(jdbcTemplate, never()).update(contains("UPDATE spd_delivery_order SET status = 'signed'"), anyLong(), anyString());
    }

    @Test
    void explainsMissingDepartmentWarehouseConfigurationInChinese() {
        when(jdbcTemplate.queryForMap(contains("FROM spd_delivery_order WHERE delivery_no = ?"), eq("PS001")))
                .thenReturn(Map.of(
                        "deliveryId", 10L,
                        "deliveryNo", "PS001",
                        "warehouseName", "Main Warehouse",
                        "deptName", "Surgery",
                        "productCode", "PC001",
                        "quantity", BigDecimal.TEN,
                        "status", "picked"
                ));

        assertThatThrownBy(() -> module.signDelivery("PS001"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("同属启用院区");
        verify(support, never()).transferAvailableFifo(anyLong(), anyLong(), anyLong(), any(), anyString(), anyLong(), anyString());
    }

    private void mockPickedDelivery() {
        when(jdbcTemplate.queryForMap(contains("FROM spd_delivery_order WHERE delivery_no = ?"), eq("PS001")))
                .thenReturn(Map.of(
                        "deliveryId", 10L, "requisitionNo", "SL001",
                        "deliveryNo", "PS001",
                        "warehouseName", "Main Warehouse", "deptName", "Surgery",
                        "productCode", "PC001",
                        "quantity", BigDecimal.TEN,
                        "status", "picked"
                ));
        when(jdbcTemplate.queryForObject(contains("SELECT COUNT(*) FROM spd_delivery_package_binding"),
                eq(Integer.class), eq(10L)))
                .thenReturn(0);
    }

    @Test
    void mismatchedSavedDestinationCannotBeOverwrittenAtSigning() {
        mockRoute();
        when(jdbcTemplate.queryForMap(contains("FROM spd_delivery_order WHERE delivery_no = ?"), eq("PS001")))
                .thenReturn(Map.of("deliveryId", 10L, "status", "picked", "requisitionNo", "SL001",
                        "destinationWarehouseId", 99L));
        assertThatThrownBy(() -> module.signDelivery("PS001")).hasMessageContaining("配送目的库");
        verify(jdbcTemplate, never()).update(contains("UPDATE spd_delivery_order"), any(Object[].class));
    }

    private void mockRoute() {
        when(jdbcTemplate.queryForList(contains("SELECT dr.source_warehouse_id"), eq("SL001")))
                .thenReturn(List.of(Map.of("sourceWarehouseId", 1L, "sourceWarehouseName", "Main Warehouse", "destinationWarehouseId", 2L, "deptId", 3L)));
    }

    private void mockLooseBatches() {
        when(jdbcTemplate.queryForList(contains("FROM spd_delivery_reservation"), eq(10L)))
                .thenReturn(List.of());
        when(jdbcTemplate.queryForList(contains("FROM spd_delivery_batch"), eq(10L)))
                .thenReturn(List.of(Map.of("sourceWarehouseId", 1L, "productId", 100L,
                        "batchId", 200L, "quantity", BigDecimal.TEN)));
    }

    private void mockProduct(String code, String name, Long productId) {
        when(jdbcTemplate.queryForMap(contains("FROM product WHERE product_code = ?"), anyString()))
                .thenReturn(Map.of("productId", productId, "productCode", code, "productName", name));
    }

    private void mockGeneratedKey(Long key) throws Exception {
        doAnswer(invocation -> {
            KeyHolder holder = invocation.getArgument(1);
            Field field = GeneratedKeyHolder.class.getDeclaredField("keyList");
            field.setAccessible(true);
            field.set(holder, List.of(Map.of("GENERATED_KEY", key)));
            return 1;
        }).when(jdbcTemplate).update(any(PreparedStatementCreator.class), any(KeyHolder.class));
    }
}
