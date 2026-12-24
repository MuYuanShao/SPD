package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContext;
import com.hospital.spd.common.PageRequest;
import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.common.service.InventoryEventCommand.TraceLink;
import com.hospital.spd.specialty.service.QuotaPackageTraceFlowService;
import com.hospital.spd.supplychain.SupplyChainSupport;
import com.hospital.spd.supplychain.service.StockReturnService.ReturnRequest;
import com.hospital.spd.supplychain.service.StockReturnService.Selection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static java.math.BigDecimal.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StockReturnServiceTest {
    private static final String KEY = "a".repeat(32);
    private static final String SOURCE = "stock_return_order";
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final SupplyChainSupport stock = mock(SupplyChainSupport.class);
    private final OperatorContext operator = mock(OperatorContext.class);
    private final DepartmentRequisitionAccessService access = mock(DepartmentRequisitionAccessService.class);
    private final QuotaPackageTraceFlowService packages = mock(QuotaPackageTraceFlowService.class);
    private final QuotaPackagePricingService pricing = mock(QuotaPackagePricingService.class);
    private final StockReturnService service = new StockReturnService(db, stock, () -> operator, access, packages, pricing);

    private void warehouse() {
        when(db.queryForList(contains("warehouse_type AS type"), eq(1L)))
                .thenReturn(List.of(Map.of("type","二级库", "deptId",7L, "campus","北")));
        when(db.queryForList(contains("FROM warehouse"), eq(Long.class), eq(2L), eq("北"))).thenReturn(List.of(2L));
    }

    private ReturnRequest submission(String kind, String type) {
        warehouse();
        when(operator.userId()).thenReturn(6L);
        when(db.queryForList(startsWith("SELECT product_id AS productId"), eq(5L)))
                .thenReturn(List.of(Map.of("productId",3L)));
        when(db.queryForList(startsWith("SELECT b.product_id AS productId"), eq(5L)))
                .thenReturn(List.of(Map.of("productId",3L)));
        when(stock.nextNo(DocumentKind.STOCK_RETURN)).thenReturn("R");
        when(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class)).thenReturn(9L);
        when(db.queryForList(contains("WHERE return_id=? FOR UPDATE"), eq(9L)))
                .thenReturn(List.of(Map.of("return_no","R")));
        when(db.queryForList(contains("balance_id AS id"), eq(1L), eq(3L), eq(4L)))
                .thenReturn(List.of(Map.of("id",5L)));
        when(db.update(contains("UPDATE inventory_balance"), eq(ONE), eq(ONE), eq(5L), eq(ONE))).thenReturn(1);
        return new ReturnRequest(kind, 1L, 2L, 8L, type, "退货", List.of(new Selection(5L, ONE)), KEY);
    }

    private void loose(long supplier, boolean highValue, BigDecimal packed) {
        when(db.queryForList(contains("AS hasTraces"), eq(5L), eq(1L))).thenReturn(List.of(
                Map.of("productId",3L, "batchId",4L, "available",ONE, "supplierId",supplier, "highValue",highValue)));
        when(db.queryForObject(contains("SUM(s.source_qty)"), eq(BigDecimal.class), eq(4L), eq(1L))).thenReturn(packed);
    }

    private void order(String status) {
        when(db.queryForList(startsWith("SELECT * FROM stock_return_order"), eq("R"))).thenReturn(List.of(
                Map.of("return_id",9L, "source_warehouse_id",1L, "destination_warehouse_id",2L,
                        "dept_id",7L, "created_by",6L, "status",status, "supplier_id",8L)));
    }

    @SafeVarargs
    private final void items(Map<String,Object>... rows) {
        when(db.queryForList(contains("FROM stock_return_item WHERE"), eq(9L))).thenReturn(List.of(rows));
    }

    private Map<String,Object> item() {
        return Map.of("item_id",10L, "product_id",3L, "batch_id",4L, "balance_id",5L, "quantity",ONE);
    }

    @Test
    void scopesOptionsHistoryAndPendingQueue() {
        assertEquals(List.of(), service.options().get("warehouses"));
        verify(access).appendScope(any(), any(), eq("w.dept_id"), isNull());
        assertTrue(service.records(false).isEmpty());
        var page = new PageRequest(1, 10, 0);
        when(db.queryForObject(startsWith("SELECT COUNT(*)"), eq(Long.class), any(Object[].class))).thenReturn(0L);
        assertEquals(0, service.pickingQueue(page).total());
        verify(db).queryForObject(contains("r.status=?"), eq(Long.class), eq("pending_confirm"));
        service.pickingQueue(page, "all");
        verify(db).queryForObject(contains("r.return_kind='department'"), eq(Long.class), eq(new Object[0]));
        assertThrows(IllegalArgumentException.class, () -> service.pickingQueue(page, "unknown"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"batch","package","trace"})
    void candidatesRequireSourceDepartmentAndTrimFilters(String type) {
        warehouse();
        Map<String,Object> row = Map.of("id",5L);
        when(db.queryForList(contains("availableQuantity"), any(Object[].class))).thenAnswer(call -> {
            var args = java.util.Arrays.asList(call.getArguments());
            assertEquals(1L, args.get(1));
            assertTrue(args.contains("B"));
            assertTrue(args.contains("%P%"));
            return List.of(row);
        });
        assertEquals(List.of(row), service.candidates(1L, type, 8L, " B ", " P "));
        verify(access).requireDepartment(7L);
    }

    @Test
    void replayIsRestrictedToOriginalOperatorAndNeverReservesAgain() {
        var request = new ReturnRequest("department",1L,2L,null,"batch","退货",List.of(),KEY);
        when(operator.userId()).thenReturn(6L, 7L);
        when(db.queryForList(contains("WHERE request_key=?"), eq(KEY))).thenReturn(List.of(
                Map.of("return_no","R","status","pending_confirm","created_by",6L)));
        assertEquals("R", service.submit(request).get("returnNo"));
        assertThrows(AccessDeniedException.class, () -> service.submit(request));
        verifyNoInteractions(stock, pricing);
    }

    @Test
    void refusesDuplicateOrNonUnitTraceSelectionsBeforeCreatingOrder() {
        warehouse();
        when(operator.userId()).thenReturn(6L);
        when(db.queryForList(startsWith("SELECT b.product_id"), eq(5L))).thenReturn(List.of(Map.of("productId",3L)));
        var unit = new Selection(5L, ONE);
        for (var lines : List.of(List.of(unit, unit), List.of(new Selection(5L,TEN)))) {
            var request = new ReturnRequest("department",1L,2L,null,"trace","退货",lines,KEY);
            assertThrows(IllegalArgumentException.class, () -> service.submit(request));
        }
        verifyNoInteractions(stock, pricing);
    }

    @Test
    void batchCannotBypassSupplierTraceOrPackageConstraints() {
        var request = submission("supplier","batch");
        loose(99L, false, ZERO);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.submit(request)).getMessage().contains("供应商"));
        loose(8L, true, ZERO);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.submit(request)).getMessage().contains("唯一码"));
        loose(8L, false, ONE);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.submit(request)).getMessage().contains("散货"));
        verify(db, never()).update(contains("UPDATE inventory_balance"), any(Object[].class));
    }

    @Test
    void consignedLooseStockCannotSkipDepartmentCredit() {
        var request = submission("supplier","batch");
        when(db.queryForList(contains("AS hasTraces"), eq(5L), eq(1L))).thenReturn(List.of(
                Map.of("productId",3L,"batchId",4L,"available",ONE,"supplierId",8L,
                        "ownership","consignment","settlementMode","department_consumption")));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.submit(request))
                .getMessage().contains("先退回一级库"));
        verify(db, never()).update(contains("UPDATE inventory_balance"), any(Object[].class));
    }

    @Test
    void departmentCreditReducesRemainingInvoiceCapacity() {
        when(db.queryForObject(contains("SELECT total_amount"),eq(BigDecimal.class),eq(9L))).thenReturn(TEN);
        when(db.queryForList(contains("FROM department_return_credit_line"),eq(BigDecimal.class),eq(9L)))
                .thenReturn(List.of(valueOf(3)));
        when(db.queryForList(contains("FROM supplier_invoice"),eq(BigDecimal.class),eq(9L)))
                .thenReturn(List.of(valueOf(6)));
        InvoiceService.requireNetPayable(db,9L,ONE);
        assertThrows(IllegalArgumentException.class, () -> InvoiceService.requireNetPayable(db,9L,valueOf(2)));
    }

    @Test
    void settledBatchWaitsForFinanceWithoutDeduction() {
        var request = submission("supplier","batch");
        loose(8L, false, ZERO);
        when(db.queryForList(contains("JOIN settlement_bill_item"), eq(Long.class), eq(9L))).thenReturn(List.of(10L));
        assertEquals("pending_finance", service.submit(request).get("status"));
        verify(db).update(contains("SET status='pending_finance'"), eq(9L));
        verify(stock).writeAudit(SOURCE,"request_credit",9L,"R","退货");
        verify(stock).nextNo(DocumentKind.STOCK_RETURN);
        verifyNoMoreInteractions(stock);
    }

    @Test
    void departmentTraceIsReservedWithoutBilling() {
        var request = submission("department","trace");
        when(db.queryForList(contains("t.lifecycle_status AS status"), eq(5L), eq(1L)))
                .thenReturn(List.of(Map.of("productId",3L,"batchId",4L,"status","signed")));
        assertEquals("pending_confirm", service.submit(request).get("status"));
        verify(db).update(contains("current_status='return_reserved'"), eq(5L));
        verify(stock).writeAudit(SOURCE,"reserve",9L,"R","退货");
        verify(stock).nextNo(DocumentKind.STOCK_RETURN);
        verifyNoMoreInteractions(stock);
    }

    @Test
    void signedPackageRequiresCompleteBatchSources() {
        var request = submission("department","package");
        when(db.queryForList(contains("package_quantity AS quantity"), eq(5L), eq(1L)))
                .thenReturn(List.of(Map.of("productId",3L,"quantity",ONE,"status","signed")));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.submit(request)).getMessage().contains("来源数量"));
        verifyNoInteractions(packages);
        when(db.queryForList(contains("s.source_qty AS quantity"), eq(5L)))
                .thenReturn(List.of(Map.of("batchId",4L,"quantity",ONE)));
        when(packages.ensureTrace(5L)).thenReturn(11L);
        assertEquals("pending_confirm", service.submit(request).get("status"));
        verify(db).update(contains("UPDATE quota_package_label"), eq("return_reserved"), eq(5L));
    }

    @Test
    void confirmationTransfersOneUnitAndLinksBothEventsToSameTrace() {
        warehouse();
        order("pending_confirm");
        items(Map.of("product_id",3L,"batch_id",4L,"balance_id",5L,"quantity",ONE,"trace_code_id",11L));
        when(db.queryForList(contains("lifecycle_status='return_reserved'"), eq(Long.class), eq(11L), eq(1L)))
                .thenReturn(List.of(11L));
        when(stock.consumeLocked(5L,1L,3L,4L,ONE,"warehouse_transfer_out",SOURCE,9L,"确认退货：R")).thenReturn(31L);
        when(stock.receiveAvailable(2L,3L,4L,ONE,"warehouse_transfer_in",SOURCE,9L,"中心库确认退库：R")).thenReturn(32L);
        assertEquals("confirmed", service.confirmWarehouseReturn("R").get("status"));
        var links = List.of(new TraceLink(11L,"high_value_unit",ONE));
        verify(stock).linkInventoryEventTraceCodes(31L, links);
        verify(stock).linkInventoryEventTraceCodes(32L, links);
        verify(db).update(contains("SET current_warehouse_id="), eq(2L), eq("in_stock"), eq(11L));
        verify(db).update(contains("SET status='confirmed'"), eq(9L));
    }

    @Test
    void confirmationIsIdempotentAndRejectsCancelledOrders() {
        warehouse();
        order("confirmed");
        assertEquals("confirmed", service.confirmWarehouseReturn("R").get("status"));
        order("cancelled");
        assertThrows(IllegalArgumentException.class, () -> service.confirmWarehouseReturn("R"));
        verifyNoInteractions(stock, pricing);
    }

    @Test
    void packageTransferRepackagesAtCenterAndMovesSourceOnce() {
        warehouse();
        order("pending_confirm");
        items(Map.of("product_id",3L,"batch_id",4L,"balance_id",5L,"quantity",ONE,"label_id",12L,"trace_code_id",11L));
        when(db.queryForList(contains("balance_id AS id"), eq(2L), eq(3L), eq(4L)))
                .thenReturn(List.of(Map.of("id",15L)));
        when(db.update(contains("UPDATE inventory_balance"), eq(ONE), eq(ONE), eq(15L), eq(ONE))).thenReturn(1);
        when(db.update(contains("UPDATE quota_package_label"), eq(2L), eq("available"), eq(12L), eq(1L))).thenReturn(1);
        assertEquals("confirmed", service.confirmWarehouseReturn("R").get("status"));
        verify(stock).consumeLocked(15L,2L,3L,4L,ONE,"quota_pack_out",SOURCE,9L,"中心库保留退回定数包：R");
        verify(db).update(contains("UPDATE quota_package_label_source"), eq(2L), eq(12L));
        verify(db).update(contains("SET current_department=NULL"), eq(12L));
    }

    @Test
    void staleTraceCannotBeRestoredAndValidCancellationRestoresSignedState() {
        order("pending_confirm");
        items(Map.of("product_id",3L,"balance_id",5L,"quantity",ONE,"trace_code_id",11L));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> service.cancelWarehouseReturn("R")).getMessage().contains("预占状态"));
        verify(db, never()).update(contains("SET status='cancelled'"), eq(9L));
        when(db.queryForList(contains("lifecycle_status='return_reserved'"), eq(Long.class), eq(11L), eq(1L)))
                .thenReturn(List.of(11L));
        assertEquals("cancelled", service.cancelWarehouseReturn("R").get("status"));
        verify(db).update(contains("SET current_warehouse_id="), eq(1L), eq("signed"), eq(11L));
    }

    @Test
    void failedConditionalReservationCannotCreateReturnLine() {
        var request = submission("department","batch");
        loose(8L, false, ZERO);
        when(db.update(contains("UPDATE inventory_balance"), eq(ONE), eq(ONE), eq(5L), eq(ONE))).thenReturn(0);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.submit(request)).getMessage().contains("库存不足"));
        verify(db, never()).update(contains("INSERT INTO stock_return_item"), any(Object[].class));
    }

    @Test
    void invalidWarehouseOrCrossCampusDestinationCannotMoveStock() {
        when(db.queryForList(contains("warehouse_type AS type"), eq(1L)))
                .thenReturn(List.of(Map.of("type","临时库")))
                .thenReturn(List.of(Map.of("type","中心库")))
                .thenReturn(List.of(Map.of("type","二级库","campus","南","deptId",7L)));
        assertThrows(IllegalArgumentException.class, () -> service.candidates(1L,"batch",null,null,null));
        assertThrows(AccessDeniedException.class, () -> service.candidates(1L,"batch",null,null,null));
        order("pending_confirm");
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> service.confirmWarehouseReturn("R")).getMessage().contains("同院区"));
        assertThrows(IllegalArgumentException.class, () -> service.candidates(1L,"unknown",null,null,null));
        verifyNoInteractions(stock, pricing);
    }

    @Test
    void invalidKeyReasonAndSelectionFailBeforeStockAccess() {
        when(operator.userId()).thenReturn(6L);
        var lines = List.of(new Selection(5L,ONE));
        for (var request : List.of(
                new ReturnRequest("department",1L,2L,null,"batch","退货",lines,"bad"),
                new ReturnRequest("department",1L,2L,null,"batch"," ",lines,KEY),
                new ReturnRequest("department",1L,2L,null,"unknown","退货",lines,KEY))) {
            assertThrows(IllegalArgumentException.class, () -> service.submit(request));
        }
        verifyNoInteractions(access, stock, pricing);
    }

    @Test
    void cancellationReleasesBothBalancesButRestoresSharedLabelOnce() {
        order("pending_confirm");
        items(Map.of("product_id",3L,"balance_id",5L,"quantity",ONE,"label_id",12L),
                Map.of("product_id",3L,"balance_id",15L,"quantity",TEN,"label_id",12L));
        when(db.update(contains("UPDATE quota_package_label"), eq(1L), eq("signed"), eq(12L), eq(1L))).thenReturn(1);
        assertEquals("cancelled", service.cancelWarehouseReturn("R").get("status"));
        verify(stock).releaseLockedToAvailable(5L,ONE);
        verify(stock).releaseLockedToAvailable(15L,TEN);
        verify(db).update(contains("UPDATE quota_package_label"), eq(1L), eq("signed"), eq(12L), eq(1L));
        verify(stock).writeAudit(SOURCE,"cancel",9L,"R","取消退货预占");
    }

    @Test
    void selfScopeCannotReleaseAnotherOperatorsStock() {
        order("pending_confirm");
        when(operator.dataScope()).thenReturn(OperatorContext.DATA_SCOPE_SELF);
        when(operator.userId()).thenReturn(99L);
        assertThrows(AccessDeniedException.class, () -> service.cancelWarehouseReturn("R"));
        verifyNoInteractions(stock, pricing);
    }

    @Test
    void financePeriodRequiresHospitalScopeAndValidMonth() {
        assertThrows(AccessDeniedException.class, () -> service.setPeriod("2026-10",true));
        verify(access).requirePermission("settlement-reconciliation:write");
        when(access.isUnrestricted()).thenReturn(true);
        assertThrows(IllegalArgumentException.class, () -> service.setPeriod("2026-13",true));
        verifyNoInteractions(db, stock);
        assertEquals(true, service.setPeriod("2026-10",true).get("open"));
        assertEquals(false, service.setPeriod("2026-10",false).get("open"));
        verify(stock).writeAudit("finance_open_period","close",null,"2026-10","财务调整开放期");
    }

    @Test
    void repeatedCreditRequiresSameReceiptAndPeriod() {
        when(access.isUnrestricted()).thenReturn(true);
        order("confirmed");
        when(db.queryForList(contains("SELECT c.receipt_no"), eq(9L))).thenReturn(List.of(
                Map.of("receipt_no","C","settlement_period","2026-10","settlement_no","S")));
        assertEquals("S", service.approveCredit("R","2026-10","C").get("settlementNo"));
        assertThrows(IllegalArgumentException.class, () -> service.approveCredit("R","2026-10","other"));
        assertThrows(IllegalArgumentException.class, () -> service.approveCredit("R","2026-11","C"));
        verifyNoInteractions(stock, pricing);
    }

    @Test
    void closedPeriodBlocksCreditBeforeCreatingBill() {
        when(access.isUnrestricted()).thenReturn(true);
        order("pending_finance");
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> service.approveCredit("R","2026-10","C")).getMessage().contains("未开放"));
        verifyNoInteractions(stock, pricing);
    }

    @Test
    void finalCreditConservesHistoricalFractionalCents() {
        assertEquals(new BigDecimal("0.3333"),StockReturnService.creditAmount(ONE,new BigDecimal("0.3333"),
                Map.of("quantity",ONE,"amount",new BigDecimal("0.3333")),Map.of("qty",ZERO,"amt",ZERO)));
    }

    @Test
    void creditCreatesNegativeBillButWaitsForHospitalScan() {
        when(access.isUnrestricted()).thenReturn(true);
        order("pending_finance");
        items(item());
        when(db.queryForList(contains("FROM finance_open_period"), eq(String.class), eq("2026-10")))
                .thenReturn(List.of("2026-10"));
        when(stock.nextNo(DocumentKind.SETTLEMENT_BILL)).thenReturn("S");
        when(db.queryForObject("SELECT LAST_INSERT_ID()",Long.class)).thenReturn(20L);
        when(db.queryForList(contains("FROM settlement_bill_item i"), eq(4L), eq(3L), eq(8L)))
                .thenReturn(List.of(Map.of("item_id",21L,"settlement_id",22L,"unit_price",TEN,"quantity",ONE,"amount",TEN)));
        when(db.queryForMap(contains("FROM supplier_return_credit_line"), eq(21L))).thenReturn(Map.of("qty",ZERO,"amt",ZERO));
        when(db.queryForObject(contains("SELECT total_amount"), eq(BigDecimal.class), eq(22L))).thenReturn(TEN);
        assertEquals("S", service.approveCredit("R","2026-10","C").get("settlementNo"));
        verify(db).update(contains("UPDATE settlement_bill SET total_amount"), eq(new BigDecimal("-10.00")), eq(20L));
        verify(stock, never()).consumeLocked(5L,1L,3L,4L,ONE,"supplier_return_out",SOURCE,9L,"确认退货：R");
        verify(db).update(contains("SET status='pending_handoff'"), eq(9L));
    }
}
