package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.supplychain.StocktakingRequest;
import com.hospital.spd.supplychain.StocktakingItemsUpdateRequest;
import com.hospital.spd.supplychain.StocktakingSheetRequest;
import com.hospital.spd.supplychain.SupplyChainSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("InventoryService 单元测试")
class InventoryServiceTest {
    @org.junit.jupiter.api.Test
    void blindResponseOnlyShowsCountedQuantities() {
        var visible = InventoryService.blindRow(Map.of("systemQty", 17, "initialQty", 12, "diffQty", -4,
                "priorActualQty", 18, "actualQty", 13, "productCode", "A", "futureBalance", 31));
        assertThat(visible).containsOnlyKeys("actualQty", "productCode", "blind")
                .containsEntry("actualQty", 13).containsEntry("blind", true);
        assertThat(new StocktakingSheetRequest(10L, null, List.of("highValue"), true).blind()).isFalse();
    }

    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private SupplyChainSupport support;

    private InventoryService service;

    @BeforeEach
    void setUp() {
        service = new InventoryService(jdbcTemplate, support);
    }

    @Test
    void draftAndOldReviewCannotAdjustStock() {
        when(jdbcTemplate.queryForMap(anyString(), anyString()))
                .thenReturn(Map.of("status", "draft"), Map.of("status", "pending", "reviewRound", 2));
        assertThatThrownBy(() -> service.approveStocktaking("PD", 1)).hasMessageContaining("待复核");
        assertThatThrownBy(() -> service.approveStocktaking("PD", 1)).hasMessageContaining("轮次");
        verifyNoInteractions(support);
    }

    @Test
    void rejectReturnsToDraftWithoutAdjustingStock() {
        when(jdbcTemplate.queryForMap(anyString(), anyString()))
                .thenReturn(Map.of("status", "pending", "reviewRound", 1, "stocktakingId", 2L));
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);
        assertThat(service.rejectStocktaking("PD", 1, "请重盘")).containsEntry("status", "draft");
        verify(jdbcTemplate).update(contains("review_round + 1"), eq("请重盘"), eq("PD"));
        verify(support).writeAudit(eq("inventory"), eq("reject_stocktaking"), eq(2L), eq("PD"), anyString());
        verifyNoMoreInteractions(support);
    }

    @Test
    void staleDraftCannotOverwriteRejectedRound() {
        when(jdbcTemplate.queryForMap(anyString(), anyString()))
                .thenReturn(Map.of("status", "draft", "reviewRound", 2));
        var stale = new StocktakingItemsUpdateRequest(1, List.of(new StocktakingItemsUpdateRequest.Item(1L, BigDecimal.ONE)));
        assertThatThrownBy(() -> service.updateStocktakingItems("PD", stale)).hasMessageContaining("轮次");
        assertThatThrownBy(() -> service.submitStocktaking("PD", stale)).hasMessageContaining("轮次");
    }

    @Test
    void partialScanCanBeSavedButCannotEnterReview() {
        when(jdbcTemplate.queryForMap(anyString(), anyString()))
                .thenReturn(Map.of("status", "draft", "reviewRound", 1, "stocktakingId", 2L));
        when(jdbcTemplate.queryForList(contains("SUM(sc.quantity)"), eq(2L)))
                .thenReturn(List.of(Map.of("itemId", 1L, "counted", BigDecimal.ONE, "systemQty", BigDecimal.TEN)));
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);
        var partial = new StocktakingItemsUpdateRequest(1, List.of(new StocktakingItemsUpdateRequest.Item(1L, BigDecimal.ONE)));
        assertThat(service.updateStocktakingItems("PD", partial)).containsEntry("updatedRows", 1);
        assertThatThrownBy(() -> service.submitStocktaking("PD", partial)).hasMessageContaining("扫码数量");
    }

    @Test
    void submitRequiresAllCountsAndAcceptsZero() {
        var blank = new StocktakingItemsUpdateRequest(1, List.of(new StocktakingItemsUpdateRequest.Item(1L, null)));
        assertThatThrownBy(() -> service.submitStocktaking("PD", blank)).hasMessageContaining("全部");
        when(jdbcTemplate.queryForMap(anyString(), anyString()))
                .thenReturn(Map.of("status", "draft", "reviewRound", 1), Map.of("stocktakingId", 2L, "itemCount", 1));
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);
        var counted = new StocktakingItemsUpdateRequest(1, List.of(new StocktakingItemsUpdateRequest.Item(1L, BigDecimal.ZERO)));
        assertThat(service.submitStocktaking("PD", counted)).containsEntry("status", "pending");
        verify(support).writeAudit(eq("inventory"), eq("submit_stocktaking"), eq(2L), eq("PD"), anyString());
        verifyNoMoreInteractions(support);
    }

    @Test
    void blocksOutOfScopeStocktakingBeforeLoadingItems() {
        var operator = new com.hospital.spd.common.OperatorContext(8L, "user", "127.0.0.1",
                java.util.List.of("ROLE_DEPT_USER"), 12L, 2);
        var scoped = new InventoryService(jdbcTemplate, support, () -> operator);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> scoped.stocktakingItems("OTHER"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Test
    void inventoryListsAndSummaryUseTheSameDepartmentScope() {
        var department = new OperatorContext(8L, "dept-test", "127.0.0.1",
                List.of("dept_user"), 7L, OperatorContext.DATA_SCOPE_DEPT);
        var scoped = new InventoryService(jdbcTemplate, support, () -> department);
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(1L);

        scoped.balances(Map.of());
        scoped.quotaPackageStock(Map.of());
        scoped.uniqueCodeStock(Map.of());
        scoped.looseStock(Map.of());

        verify(jdbcTemplate, times(4)).queryForObject(contains("AND w.dept_id = ?"), eq(Long.class), eq(7L));
        verify(jdbcTemplate, times(3)).queryForList(contains("AND w.dept_id = ?"), eq(7L), anyInt(), eq(0));
        verify(jdbcTemplate).queryForList(contains("AND w.dept_id = ?"), eq(7L), anyInt(), eq(0L));
        verify(jdbcTemplate).queryForMap(contains("AND w.dept_id = ?"), eq(7L));
    }

    @Test
    @DisplayName("定数包库存包含配送签收后仍在科室的包")
    void quotaPackageStockIncludesSignedDepartmentPackages() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(0L);
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());

        service.quotaPackageStock(Map.of("page", "1", "size", "20"));

        verify(jdbcTemplate).queryForList(argThat((String sql) ->
                sql.contains("qpl.status IN ('pending_print', 'available', 'signed')")), eq(20), eq(0));
    }

    @Test
    void refusesStaleSnapshotEvenWhenTheBalanceRemainsNonNegative() {
        when(jdbcTemplate.queryForList(contains("FROM system_config"), eq(String.class), eq("stock.loss_owners")))
                .thenReturn(List.of());
        when(jdbcTemplate.queryForMap(contains("FROM inventory_stocktaking"), eq("PD-STALE")))
                .thenReturn(Map.of("stocktakingId", 301L, "warehouseId", 10L, "status", "pending", "reviewRound", 1));
        when(jdbcTemplate.queryForList(contains("FROM inventory_stocktaking_item"), eq(301L)))
                .thenReturn(List.of(Map.of("productId", 20L, "balanceId", 1L, "batchId", 30L,
                        "actualQty", new BigDecimal("9"), "diffQty", new BigDecimal("-1"), "snapshotEventId", 5L)));
        when(jdbcTemplate.queryForList(contains("SELECT balance_id FROM inventory_balance"), eq(10L), eq(20L))).thenReturn(List.of());
        when(jdbcTemplate.queryForList(contains("SELECT event_id FROM inventory_event"), eq(Long.class), eq(10L), eq(20L)))
                .thenReturn(List.of(6L));
        assertThatThrownBy(() -> service.approveStocktaking("PD-STALE", 1)).hasMessageContaining("快照");
        verify(support, never()).adjustAvailable(anyLong(), anyLong(), anyLong(), anyLong(), any(), anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void refusesScalarAdjustmentsToProtectedPackageOrUniqueCodeStock() {
        when(jdbcTemplate.queryForMap(contains("FROM inventory_stocktaking"), eq("PD-TRACE")))
                .thenReturn(Map.of("stocktakingId", 302L, "warehouseId", 10L, "status", "pending", "reviewRound", 1));
        when(jdbcTemplate.queryForList(contains("FROM inventory_stocktaking_item"), eq(302L)))
                .thenReturn(List.of(Map.of("productId", 20L, "balanceId", 1L, "batchId", 30L,
                        "actualQty", new BigDecimal("9"), "diffQty", new BigDecimal("-1"), "snapshotEventId", 0L)));
        when(jdbcTemplate.queryForObject(contains("EXISTS(SELECT 1 FROM product"), eq(Long.class), any(Object[].class)))
                .thenReturn(1L);
        assertThatThrownBy(() -> service.approveStocktaking("PD-TRACE", 1)).hasMessageContaining("不能直接");
        verify(support, never()).adjustAvailable(anyLong(), anyLong(), anyLong(), anyLong(), any(), anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void incompleteSheetCannotCommitEvenTheFirstApprovalVote() {
        var approvals = mock(com.hospital.spd.system.service.ApprovalFlowGuard.class);
        var subject = new InventoryService(jdbcTemplate, support, com.hospital.spd.common.OperatorContext::system, approvals);
        when(jdbcTemplate.queryForMap(contains("FROM inventory_stocktaking"), eq("PD-BLANK")))
                .thenReturn(Map.of("stocktakingId", 303L, "warehouseId", 10L, "status", "pending", "reviewRound", 1));
        when(jdbcTemplate.queryForList(contains("FROM inventory_stocktaking_item"), eq(303L)))
                .thenReturn(List.of(Map.of("productId", 20L)));
        assertThatThrownBy(() -> subject.approveStocktaking("PD-BLANK", 1)).hasMessageContaining("实盘数量");
        verifyNoInteractions(approvals);
    }

    // ==================== 库存余额查询 ====================

    @Test
    @DisplayName("选择盘点范围后预览当前库房库存明细")
    void shouldPreviewCurrentWarehouseStockForSelectedScopes() {
        when(jdbcTemplate.queryForList(contains("AS departmentBound"), eq(10L)))
                .thenReturn(List.of(Map.of("departmentBound", 0)));
        when(jdbcTemplate.queryForList(contains("AS systemQty"), any(Object[].class))).thenReturn(List.of(Map.of(
                "productId", 1L, "productCode", "P001", "productName", "注射器",
                "systemQty", BigDecimal.TEN)));

        Map<String, Object> result = service.previewStocktakingSheet(
                new StocktakingSheetRequest(10L, null, List.of("highValue", "quotaPackage"), false));

        assertThat((List<?>) result.get("rows")).hasSize(1);
        verify(jdbcTemplate).queryForList(argThat((String sql) -> sql.contains("p.is_high_value = 1")
                && sql.contains("p.is_quota_managed = 1") && !sql.contains("bal.location_id IS NULL") && sql.contains("AS initialQty")
                && sql.contains("HAVING systemQty <> 0")),
                any(Object[].class));
    }

    @Test
    void departmentWarehouseRequiresItsOwnDepartmentId() {
        when(jdbcTemplate.queryForList(contains("AS departmentBound"), eq(10L)))
                .thenReturn(List.of(Map.of("departmentBound", 1, "deptId", 17L)));
        assertThatThrownBy(() -> service.previewStocktakingSheet(
                new StocktakingSheetRequest(10L, 18L, List.of("highValue"), false)))
                .hasMessageContaining("不一致");
        when(jdbcTemplate.queryForList(contains("FROM sys_dept"), eq(17L)))
                .thenReturn(List.of(Map.of("deptName", "骨科")));
        service.previewStocktakingSheet(new StocktakingSheetRequest(10L, null, List.of("highValue"), false));
        verify(jdbcTemplate).queryForList(contains("FROM sys_dept"), eq(17L));
    }

    @Test
    void explicitlyIncludeZeroStockInPreview() {
        when(jdbcTemplate.queryForList(contains("AS departmentBound"), eq(10L)))
                .thenReturn(List.of(Map.of("departmentBound", 0)));
        service.previewStocktakingSheet(new StocktakingSheetRequest(10L, null, List.of("highValue"), true));
        verify(jdbcTemplate).queryForList(argThat((String sql) -> sql.contains("COALESCE(SUM(bal.available_qty), 0)")
                && !sql.contains("HAVING")), any(Object[].class));
    }

    @Nested
    @DisplayName("balances() 库存余额查询")
    class BalancesTest {

        @Test
        void sortsBalancesBeforePaginatingInBothDirections() {
            for (String direction : List.of("asc", "desc")) {
                service.balances(Map.of("sortBy", "qty", "sortDirection", direction, "page", "2", "size", "20"));
                String order = "ORDER BY qty " + direction.toUpperCase(java.util.Locale.ROOT)
                        + ", w.warehouse_name, p.product_code, w.warehouse_id, p.product_id LIMIT ? OFFSET ?";
                verify(jdbcTemplate).queryForList(contains(order), eq(20), eq(20));
            }
        }

        @Test
        @DisplayName("无筛选条件时返回全部库存汇总")
        void shouldReturnAllBalances() {
            Map<String, String> params = Map.of("page", "1", "size", "20");
            Map<String, Object> summaryMap = Map.of(
                    "batchCount", 50L, "availableQty", BigDecimal.valueOf(10000),
                    "lockedQty", BigDecimal.ZERO, "isolatedQty", BigDecimal.ZERO
            );
            when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(50L);
            when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(
                    Map.of("productCode", "P001", "qty", BigDecimal.valueOf(200))
            ));
            when(jdbcTemplate.queryForMap(anyString())).thenReturn(summaryMap);

            Map<String, Object> result = service.balances(params);

            assertThat(result.get("total")).isEqualTo(50L);
            assertThat(result.get("rows")).asList().hasSize(1);
            assertThat(result.get("summary")).isNotNull();
            verify(jdbcTemplate).queryForList(
                    argThat((String sql) -> !sql.contains("location_id IS NULL")
                            && sql.contains("SUM(available_qty)")
                            && sql.contains("quota_package_label")
                            && sql.contains("package_quantity")
                            && sql.contains("COALESCE(lo.loose_qty, 0) + COALESCE(qp.packaged_qty, 0)")),
                    eq(20), eq(0));
            verify(jdbcTemplate).queryForMap(
                    argThat((String sql) -> sql.contains("SUM(bc.batch_count)")
                            && sql.contains("SUM(lo.locked_qty)")
                            && sql.contains("SUM(lo.isolated_qty)")
                            && sql.contains("UNION")));
        }

        @Test
        @DisplayName("按仓库名称筛选时返回过滤结果")
        void shouldReturnFilteredByWarehouse() {
            Map<String, String> params = Map.of("page", "1", "size", "10", "warehouseName", "主仓库");
            when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(10L);
            when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(
                    Map.of("balanceId", 2L, "productCode", "P002", "availableQty", BigDecimal.valueOf(500))
            ));
            when(jdbcTemplate.queryForMap(anyString(), any(Object[].class))).thenReturn(
                    Map.of("batchCount", 10L, "availableQty", BigDecimal.valueOf(500),
                            "lockedQty", BigDecimal.ZERO, "isolatedQty", BigDecimal.ZERO));

            Map<String, Object> result = service.balances(params);

            assertThat(result.get("total")).isEqualTo(10L);
        }

        @Test
        @DisplayName("无匹配数据时返回空列表")
        void shouldReturnEmptyWhenNoResults() {
            Map<String, String> params = Map.of("page", "1", "size", "20");
            when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(0L);
            when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());
            when(jdbcTemplate.queryForMap(anyString())).thenReturn(
                    Map.of("batchCount", 0L, "availableQty", BigDecimal.ZERO,
                            "lockedQty", BigDecimal.ZERO, "isolatedQty", BigDecimal.ZERO));

            Map<String, Object> result = service.balances(params);

            assertThat(result.get("total")).isEqualTo(0L);
            assertThat(result.get("rows")).asList().isEmpty();
        }
    }

    // ==================== 批次查询 ====================

    @Nested
    @DisplayName("batches() 批次查询")
    class BatchesTest {

        @Test
        @DisplayName("成功返回批次列表")
        void shouldReturnBatchList() {
            Map<String, String> params = Map.of("page", "1", "size", "20");
            when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(30L);
            when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(
                    Map.of("batchId", 1L, "systemBatchNo", "PC2026060100001",
                            "productCode", "P001")
            ));

            Map<String, Object> result = service.batches(params);

            assertThat((List<?>) result.get("rows")).hasSize(1);
            assertThat(result.get("total")).isEqualTo(30L);
        }

        @Test
        @DisplayName("无匹配批次时返回空列表")
        void shouldReturnEmptyWhenNoResults() {
            Map<String, String> params = Map.of("page", "1", "size", "20");
            when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(0L);
            when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());

            Map<String, Object> result = service.batches(params);

            assertThat((List<?>) result.get("rows")).isEmpty();
        }
    }

    // ==================== 创建盘点 ====================

    @Nested
    @DisplayName("createStocktaking() 创建盘点")
    class CreateStocktakingTest {

        @Test
        @DisplayName("成功创建盘点单")
        void shouldCreateStocktakingSuccessfully() {
            StocktakingRequest request = new StocktakingRequest(
                    "主仓库", "PC2026060100001", BigDecimal.valueOf(150), "动态盘点"
            );
            when(jdbcTemplate.queryForMap(anyString(), anyString(), anyString())).thenReturn(
                    Map.of("balanceId", 1L, "warehouseId", 10L,
                            "productId", 20L, "batchId", 30L,
                            "availableQty", BigDecimal.valueOf(100))
            );
            when(support.nextNo(any(DocumentKind.class))).thenReturn("PD20260601001");
            PurchaseOrderServiceTest.mockKeyHolderInsert(jdbcTemplate, 200L);
            doReturn(1).when(jdbcTemplate).update(anyString(), any(Object[].class));

            Map<String, Object> result = service.createStocktaking(request);

            assertThat(result).containsKey("stocktakingNo");
            assertThat(result.get("stocktakingNo")).isEqualTo("PD20260601001");
            assertThat(result.get("diffQty")).isEqualTo(BigDecimal.valueOf(50));
        }

        @Test
        @DisplayName("实际数量少于系统数量时盘亏")
        void shouldCreateStocktakingWithNegativeDiff() {
            StocktakingRequest request = new StocktakingRequest(
                    "主仓库", "PC2026060100001", BigDecimal.valueOf(80), "亏损盘点"
            );
            when(jdbcTemplate.queryForMap(anyString(), anyString(), anyString())).thenReturn(
                    Map.of("balanceId", 1L, "warehouseId", 10L,
                            "productId", 20L, "batchId", 30L,
                            "availableQty", BigDecimal.valueOf(100))
            );
            when(support.nextNo(any(DocumentKind.class))).thenReturn("PD20260601002");
            PurchaseOrderServiceTest.mockKeyHolderInsert(jdbcTemplate, 201L);
            doReturn(1).when(jdbcTemplate).update(anyString(), any(Object[].class));

            Map<String, Object> result = service.createStocktaking(request);

            assertThat(result.get("diffQty")).isEqualTo(BigDecimal.valueOf(-20));
        }

        @Test
        @DisplayName("库存余额不存在时抛出异常")
        void shouldThrowWhenBalanceNotFound() {
            StocktakingRequest request = new StocktakingRequest(
                    "不存在仓库", "NONEXISTENT", BigDecimal.TEN, null
            );
            when(jdbcTemplate.queryForMap(anyString(), anyString(), anyString()))
                    .thenThrow(new EmptyResultDataAccessException(1));

            assertThatThrownBy(() -> service.createStocktaking(request))
                    .isInstanceOf(EmptyResultDataAccessException.class);
        }
    }

    // ==================== 审批盘点 ====================

    @Nested
    @DisplayName("approveStocktaking() 审批盘点")
    class ApproveStocktakingTest {

        @Test
        @DisplayName("成功审批盘点单（盘盈）")
        void shouldApproveStocktakingWithProfit() {
            String stocktakingNo = "PD20260601001";
            when(jdbcTemplate.queryForMap(anyString(), anyString()))
                    .thenReturn(Map.of("stocktakingId", 200L, "warehouseId", 10L, "status", "pending", "reviewRound", 1));
            when(jdbcTemplate.queryForList(anyString(), any(Object[].class)))
                    .thenReturn(List.of(
                            Map.of("itemId", 1L, "balanceId", 1L, "productId", 20L,
                                    "batchId", 30L, "diffQty", BigDecimal.valueOf(50),
                                    "actualQty", BigDecimal.valueOf(150), "snapshotEventId", 0L)
                    ));
            when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);

            Map<String, Object> result = service.approveStocktaking(stocktakingNo, 1);

            assertThat(result.get("status")).isEqualTo("approved");
            verify(support).adjustAvailable(1L, 10L, 20L, 30L, BigDecimal.valueOf(50),
                    "stocktaking_profit", "inventory_stocktaking", 200L,
                    "stocktaking approval generated inventory adjustment");
        }

        @Test
        @DisplayName("成功审批盘点单（盘亏，库存充足）")
        void shouldApproveStocktakingWithLoss() {
            String stocktakingNo = "PD20260601002";
            when(jdbcTemplate.queryForMap(anyString(), anyString()))
                    .thenReturn(Map.of("stocktakingId", 201L, "warehouseId", 10L, "status", "pending", "reviewRound", 1));
            when(jdbcTemplate.queryForList(anyString(), any(Object[].class)))
                    .thenReturn(List.of(
                            Map.of("itemId", 2L, "balanceId", 2L, "productId", 21L,
                                    "batchId", 31L, "diffQty", BigDecimal.valueOf(-30),
                                    "actualQty", BigDecimal.valueOf(70), "snapshotEventId", 0L)
                    ));
            when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);

            Map<String, Object> result = service.approveStocktaking(stocktakingNo, 1);

            assertThat(result.get("status")).isEqualTo("approved");
            verify(support).adjustAvailable(2L, 10L, 21L, 31L, BigDecimal.valueOf(-30),
                    "stocktaking_loss", "inventory_stocktaking", 201L,
                    "stocktaking approval generated inventory adjustment");
        }

        @Test
        @DisplayName("盘亏会导致负库存时禁止审核")
        void shouldThrowWhenLossCausesNegativeStock() {
            String stocktakingNo = "PD20260601003";
            when(jdbcTemplate.queryForMap(anyString(), anyString()))
                    .thenReturn(Map.of("stocktakingId", 202L, "warehouseId", 10L, "status", "pending", "reviewRound", 1));
            when(jdbcTemplate.queryForList(anyString(), any(Object[].class)))
                    .thenReturn(List.of(
                            Map.of("itemId", 3L, "balanceId", 3L, "productId", 22L,
                                    "batchId", 32L, "diffQty", BigDecimal.valueOf(-200),
                                    "actualQty", BigDecimal.ZERO, "snapshotEventId", 0L)
                    ));
            when(support.adjustAvailable(eq(3L), eq(10L), eq(22L), eq(32L), eq(BigDecimal.valueOf(-200)),
                    eq("stocktaking_loss"), eq("inventory_stocktaking"), eq(202L), anyString()))
                    .thenThrow(new IllegalArgumentException("盘亏会形成负库存"));

            assertThatThrownBy(() -> service.approveStocktaking(stocktakingNo, 1))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("盘亏会形成负库存");
        }

        @Test
        @DisplayName("已审批的盘点单不能重复审批")
        void shouldThrowWhenAlreadyApproved() {
            String stocktakingNo = "PD20260601004";
            when(jdbcTemplate.queryForMap(anyString(), anyString()))
                    .thenReturn(Map.of("stocktakingId", 203L, "warehouseId", 10L, "status", "approved"));

            assertThatThrownBy(() -> service.approveStocktaking(stocktakingNo, 1))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("待复核");
        }

        @Test
        @DisplayName("盘点单不存在时抛出异常")
        void shouldThrowWhenStocktakingNotFound() {
            String stocktakingNo = "NONEXISTENT";
            when(jdbcTemplate.queryForMap(anyString(), anyString()))
                    .thenThrow(new EmptyResultDataAccessException(1));

            assertThatThrownBy(() -> service.approveStocktaking(stocktakingNo, 1))
                    .isInstanceOf(EmptyResultDataAccessException.class);
        }
    }
    @Test
    void rejectsPartiallyCountedSheetBeforeAnyInventoryAdjustment() {
        when(jdbcTemplate.queryForMap(anyString(), anyString()))
                .thenReturn(Map.of("stocktakingId", 200L, "warehouseId", 10L, "status", "pending", "reviewRound", 1));
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(Map.of("itemId", 1L, "balanceId", 1L, "productId", 20L,
                        "batchId", 30L, "actualQty", BigDecimal.TEN, "diffQty", BigDecimal.ONE),
                        new java.util.HashMap<>(Map.of("itemId", 2L))));
        assertThatThrownBy(() -> service.approveStocktaking("PD-INCOMPLETE", 1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("全部明细");
        org.mockito.Mockito.verifyNoInteractions(support);
    }

}
