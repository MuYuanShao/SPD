package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.supplychain.SupplyChainSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OperationalRiskModuleTest {

    @Mock private JdbcTemplate jdbcTemplate;
    @Mock private SupplyChainSupport support;
    private OperationalRiskModule module;

    @BeforeEach
    void setUp() {
        module = new OperationalRiskModule(jdbcTemplate, support, mock(com.hospital.spd.common.DataScopeService.class));
        org.mockito.Mockito.lenient().when(jdbcTemplate.queryForList(contains("FROM system_config"),eq(String.class),eq("quality.freeze_rules")))
                .thenReturn(java.util.List.of());
        org.mockito.Mockito.lenient().when(jdbcTemplate.queryForMap(contains("FROM product WHERE product_id = ?"), org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(Map.of("productId", 100L));
        org.mockito.Mockito.lenient().when(jdbcTemplate.queryForList(contains("FROM spd_delivery_reservation r"), any(Object[].class)))
                .thenReturn(java.util.List.of());
        org.mockito.Mockito.lenient().when(jdbcTemplate.queryForList(contains("FROM quota_packing_task_reservation r"), any(Object[].class)))
                .thenReturn(java.util.List.of());
        org.mockito.Mockito.lenient().when(jdbcTemplate.queryForList(contains("SELECT trace.trace_code_id"), eq(Long.class), any(Object[].class)))
                .thenReturn(java.util.List.of());
        org.mockito.Mockito.lenient().when(jdbcTemplate.queryForList(contains("SELECT warehouse_id FROM warehouse WHERE"), eq(Long.class), any(Object[].class)))
                .thenReturn(java.util.List.of(10L));
    }

    @Test
    void recallBatchesWithoutProductReturnsEmptyRows() {
        assertThat(module.recallBatches("", ""))
                .containsEntry("rows", java.util.List.of());
        verify(jdbcTemplate, never()).queryForList(contains("inventory_balance"), any(Object[].class));
    }

    @Test
    void isolationKeepsStockInOriginalWarehouse() {
        org.mockito.Mockito.doReturn(java.util.List.of()).when(jdbcTemplate).queryForList(contains("SELECT e.event_id eventId"), any(Object[].class));
        when(jdbcTemplate.queryForMap(contains("FROM product WHERE product_code = ?"), anyString()))
                .thenReturn(Map.of("productId", 100L, "productCode", "PC001", "productName", "耗材"));
        when(jdbcTemplate.queryForList(contains("converted_stock"), any(Object[].class)))
                .thenReturn(java.util.List.of(Map.of("warehouseId", 20L, "warehouseName", "二级库", "batchId", 66L,
                        "looseQty", BigDecimal.valueOf(5), "packageQty", BigDecimal.ZERO, "totalQty", BigDecimal.valueOf(5))));
        when(jdbcTemplate.queryForList(contains("FROM spd_delivery_reservation r"), eq(20L), eq(100L), eq(66L)))
                .thenReturn(java.util.List.of(Map.of("reservationId", 22L, "deliveryId", 31L, "balanceId", 111L,
                        "quantity", BigDecimal.valueOf(3), "deliveryType", "loose")));
        when(jdbcTemplate.update(contains("UPDATE spd_delivery_reservation"), eq(22L))).thenReturn(1);
        when(support.nextNo(DocumentKind.RECALL_EVENT)).thenReturn("ZH-ISOLATE");
        PurchaseOrderServiceTest.mockKeyHolderInsert(jdbcTemplate, 99L);

        module.createRecall(Map.of("businessType", "isolate", "scope", "secondary", "warehouseName", "二级库",
                "productCode", "PC001", "batchNo", "B001", "reason", "质量异常"));

        verify(support).releaseLockedToAvailable(111L, BigDecimal.valueOf(3));
        verify(jdbcTemplate).update(contains("UPDATE spd_delivery_order d SET quantity"), eq(31L));
        verify(support).isolateSpecificBatch(20L, 100L, 66L, BigDecimal.valueOf(5), "recall_event", 99L, "质量异常");
        verify(support, never()).transferSpecificBatch(any(), any(), any(), any(), any(), anyString(), any(), anyString());
        verify(jdbcTemplate, never()).queryForMap(contains("warehouse_type LIKE '%一级%'"));
    }

    @Test
    void dispatchesSecondaryInventoryWithoutReceivingOrIsolatingIt() {
        when(jdbcTemplate.queryForMap(contains("FROM product WHERE product_code = ?"), anyString()))
                .thenReturn(Map.of("productId", 100L, "productCode", "PC001", "productName", "支架"));
        when(jdbcTemplate.queryForList(contains("converted_stock"), any(Object[].class)))
                .thenReturn(java.util.List.of(Map.of(
                        "warehouseId", 20L, "batchId", 66L,
                        "looseQty", BigDecimal.valueOf(2), "packageQty", BigDecimal.ZERO,
                        "totalQty", BigDecimal.valueOf(2))));
        when(jdbcTemplate.queryForList(contains("FROM warehouse"), any(Object[].class)))
                .thenReturn(java.util.List.of(Map.of("warehouseId", 10L, "warehouseName", "一级库")));
        when(support.nextNo(DocumentKind.RECALL_EVENT)).thenReturn("ZH20260710001");
        PurchaseOrderServiceTest.mockKeyHolderInsert(jdbcTemplate, 88L);

        Map<String, Object> result = module.createRecall(Map.of(
                "scope", "secondary", "warehouseName", "二级库", "productCode", "PC001",
                "batchNo", "PC2026071001", "reason", "质量异常"));

        assertThat(result).containsEntry("status", "pending_receipt");
        verify(support).consumeSpecificBatchEvent(20L, 100L, 66L, BigDecimal.valueOf(2),
                "warehouse_transfer_out", "recall_event", 88L, "召回退库出库，待中心库签收：质量异常");
        verify(support, never()).receiveAvailable(any(), any(), any(), any(), anyString(), anyString(), any(), anyString());
        verify(support, never()).isolateSpecificBatch(any(), any(), any(), any(), anyString(), any(), anyString());
    }

    @Test
    void rejectsRecallIfTheOnlyStockIsAlreadyInTheDestination() {
        when(jdbcTemplate.queryForMap(contains("FROM product WHERE product_code = ?"), anyString()))
                .thenReturn(Map.of("productId", 100L, "productCode", "PC001", "productName", "支架"));
        when(jdbcTemplate.queryForList(contains("converted_stock"), any(Object[].class)))
                .thenReturn(java.util.List.of(Map.of(
                        "warehouseId", 10L, "batchId", 66L,
                        "looseQty", BigDecimal.valueOf(5), "packageQty", BigDecimal.ZERO,
                        "totalQty", BigDecimal.valueOf(5))));
        when(jdbcTemplate.queryForList(contains("FROM warehouse"), any(Object[].class)))
                .thenReturn(java.util.List.of(Map.of("warehouseId", 10L, "warehouseName", "主仓库")));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> module.createRecall(Map.of(
                "scope", "primary", "warehouseName", "主仓库", "productCode", "PC001",
                "batchNo", "PC2026071001", "reason", "批次召回")))
                .hasMessageContaining("无可退回中心库的库存");
        verify(support, never()).transferSpecificBatch(any(), any(), any(), any(), any(), anyString(), any(), anyString());
    }

    @Test
    void listsAvailableBatchesForRecall() {
        when(jdbcTemplate.queryForMap(contains("FROM product WHERE product_code = ?"), anyString()))
                .thenReturn(Map.of("productId", 100L, "productCode", "PC001"));
        when(jdbcTemplate.queryForList(contains("SELECT warehouse_id FROM warehouse WHERE"), eq(Long.class), any(Object[].class)))
                .thenReturn(java.util.List.of(10L));
        when(jdbcTemplate.queryForList(contains("FROM inventory_balance bal"), any(Object[].class)))
                .thenReturn(java.util.List.of(Map.of("batchId", 66L, "systemBatchNo", "PC2026071001", "availableQty", BigDecimal.valueOf(5))));

        Map<String, Object> result = module.recallBatches("PC001", "主仓库");

        assertThat(result).containsKey("rows");
        assertThat(((java.util.List<?>) result.get("rows"))).hasSize(1);
    }

    @Test
    void unpacksQuotaPackageBeforePrimaryWarehouseIsolation() {
        org.mockito.Mockito.doReturn(java.util.List.of()).when(jdbcTemplate).queryForList(contains("SELECT e.event_id eventId"), any(Object[].class));
        when(jdbcTemplate.queryForMap(contains("FROM product WHERE product_code = ?"), anyString()))
                .thenReturn(Map.of("productId", 100L, "productCode", "PC001", "productName", "耗材"));
        when(jdbcTemplate.queryForList(contains("converted_stock"), any(Object[].class)))
                .thenReturn(java.util.List.of(Map.of(
                        "warehouseId", 10L, "batchId", 66L,
                        "looseQty", BigDecimal.ZERO, "packageQty", BigDecimal.valueOf(5),
                        "totalQty", BigDecimal.valueOf(5))));
        when(jdbcTemplate.queryForList(contains("FROM quota_package_label qpl"), eq(10L), eq(100L), eq(66L)))
                .thenReturn(java.util.List.of(Map.of("labelId", 7L, "labelNo", "D001", "status", "available",
                        "warehouseId", 10L, "productId", 100L, "packageQuantity", BigDecimal.valueOf(5))));
        when(jdbcTemplate.queryForList(contains("FROM quota_package_label_source qpls"), eq(7L)))
                .thenReturn(java.util.List.of(Map.of("batchId", 66L, "sourceQty", BigDecimal.valueOf(5), "warehouseId", 10L, "batchProductId", 100L)));
        when(support.nextNo(DocumentKind.RECALL_EVENT)).thenReturn("ZH003");
        PurchaseOrderServiceTest.mockKeyHolderInsert(jdbcTemplate, 90L);

        module.createRecall(Map.of("businessType", "isolate", "scope", "all", "productCode", "PC001",
                "batchNo", "PC2026071001", "reason", "批次召回"));

        verify(support).receiveAvailable(10L, 100L, 66L, BigDecimal.valueOf(5),
                "quota_unpack_in", "recall_event", 90L, "召回自动解包：批次召回");
        verify(support).writePackageEvent(eq(jdbcTemplate), eq(7L), eq("recall_unpack_to_loose"), eq("available"), eq("void"),
                eq(BigDecimal.valueOf(5)), eq("召回自动解包：批次召回"));
    }
}
