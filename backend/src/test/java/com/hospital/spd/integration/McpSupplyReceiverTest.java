package com.hospital.spd.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.supplychain.ReceivingOrderRequest;
import com.hospital.spd.supplychain.service.ReceivingOrderService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;
import java.util.Map;
import static java.math.BigDecimal.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class McpSupplyReceiverTest {
    private static final String KEY = "84200000-0000-4000-8000-000000000001";
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ReceivingOrderService receiving = mock(ReceivingOrderService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final MockEnvironment env = new MockEnvironment().withProperty("SPD_MCP_ORGANIZATION", "H")
            .withProperty("SPD_MCP_SUPPLY_ENABLED", "true");
    private final McpSupplyReceiver receiver = new McpSupplyReceiver(db, env, receiving, audit);
    private final ObjectNode wire = new ObjectMapper().createObjectNode().put("messageId", KEY)
            .put("organization", "H").put("sourceSystem", "MCP-UI").put("schemaVersion", "3.0")
            .put("documentType", "supply");
    private final ObjectNode payload = wire.putObject("payload").put("orderNo", "PO").put("supplierCode", "S")
            .put("warehouseCode", "W").put("supplyNo", "D").put("externalOperator", "test");
    private final ObjectNode line = payload.putArray("items").addObject().put("supplyLineId", "A")
            .put("orderLineId", "8").put("productCode", "P").put("unit", "盒").put("quantity", "3")
            .put("productionDate", "2020-01-01").put("expireDate", "2099-01-01").put("productionBatchNo", "B");

    private void order() {
        when(db.queryForList(contains("FROM purchase_order po"), eq("PO"), eq("S")))
                .thenReturn(List.of(Map.of("purchase_order_id", 1L, "supplier_id", 2L, "order_status", "approved")));
        when(db.queryForList(contains("AS remaining"), eq(1L)))
                .thenReturn(List.of(Map.of("item_id", 8L, "product_code", "P", "unit", "盒", "remaining", valueOf(5))));
        when(db.queryForList(contains("FROM receiving_order_item roi"), eq(1L))).thenReturn(List.of(
                Map.of("purchase_order_item_id", 8L, "quantity", ONE), Map.of("product_code", "P", "quantity", ONE)));
    }

    private void receipt(String status) {
        when(db.queryForList(contains("FROM mcp_supply_receipt map"), eq(KEY), eq("H"), eq("S")))
                .thenReturn(List.of(Map.of("supply_no","D", "order_no","PO", "receiving_no","R",
                        "receiving_order_id",9L, "receiving_status",status)));
    }

    @Test
    void rejectsWrongOrganizationProtocolOrDisabledIntegrationBeforeDatabaseAccess() {
        assertThrows(IllegalArgumentException.class, () -> receiver.options("other","PO","S"));
        assertThrows(IllegalArgumentException.class, () -> receiver.receive(KEY, wire.put("schemaVersion","2.0")));
        env.setProperty("SPD_MCP_SUPPLY_ENABLED","false");
        assertThrows(IllegalStateException.class, () -> receiver.receive(KEY, wire));
        verifyNoInteractions(db, receiving, audit);
    }

    @Test
    void subtractsLineAndLegacyProductReservations() {
        order();
        assertEquals(List.of(Map.of("lineId","8","productCode","P","unit","盒","remainingQuantity","3")),
                receiver.options("H","PO","S").get("items"));
    }

    @Test
    void createsDraftForExactlyTheRemainingQuantityAndAuditsOnce() {
        order();
        receipt("draft");
        when(receiving.create(any(ReceivingOrderRequest.class))).thenReturn(Map.of("receivingNo","R"));
        when(db.queryForObject(contains("FROM receiving_order WHERE"), eq(Long.class), eq("R"))).thenReturn(9L);
        var result = receiver.receive(KEY, wire);
        assertEquals("draft", result.get("receivingStatus"));
        assertFalse(result.containsKey("quantities"));
        var request = ArgumentCaptor.forClass(ReceivingOrderRequest.class);
        verify(receiving).create(request.capture());
        verifyNoMoreInteractions(receiving);
        assertEquals("PO", request.getValue().purchaseOrderNo());
        assertEquals("W", request.getValue().warehouseCode());
        var item = request.getValue().items().get(0);
        assertEquals(8L, item.purchaseOrderItemId());
        assertEquals(valueOf(3), item.quantity());
        verify(audit).record(eq("mcp_supply"), eq("receive"), eq(9L), eq("D"), contains("test"));
    }

    @Test
    void identicalReplayReturnsReceiptButChangedContentConflicts() {
        receipt("draft");
        when(db.queryForList(contains("SELECT payload_hash"), eq(KEY)))
                .thenReturn(List.of(Map.of("payload_hash",Phase3Json.hash(wire))));
        assertEquals("R", receiver.receive(KEY, wire).get("receivingNo"));
        line.put("quantity","1");
        assertThrows(McpSupplyReceiver.Conflict.class, () -> receiver.receive(KEY, wire));
        verifyNoInteractions(receiving, audit);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0","-1","1.5","01","4",""})
    void rejectsInvalidOrExcessQuantity(String quantity) {
        order();
        line.put("quantity", quantity);
        assertThrows(IllegalArgumentException.class, () -> receiver.receive(KEY, wire));
        verifyNoInteractions(receiving, audit);
    }

    @Test
    void concurrentReplayIsCheckedAgainUnderLock() {
        order();
        receipt("draft");
        when(db.queryForList(contains("SELECT payload_hash"), eq(KEY)))
                .thenReturn(List.of()).thenReturn(List.of(Map.of("payload_hash",Phase3Json.hash(wire))));
        assertEquals("R", receiver.receive(KEY, wire).get("receivingNo"));
        verify(db).queryForList(contains("message_id=? FOR UPDATE"), eq(KEY));
        verifyNoInteractions(receiving, audit);
    }

    @Test
    void differentMessageCannotReuseSupplyNumberOnSameOrder() {
        order();
        when(db.queryForList(contains("supply_no=?"), eq("H"), eq("S"), eq("D"), eq(1L)))
                .thenReturn(List.of(Map.of("message_id","other")));
        assertThrows(McpSupplyReceiver.Conflict.class, () -> receiver.receive(KEY, wire));
        verifyNoInteractions(receiving, audit);
    }

    @ParameterizedTest
    @ValueSource(strings = {"productCode","unit","orderLineId"})
    void rejectsMismatchedOrderLine(String field) {
        order();
        line.put(field,"99");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> receiver.receive(KEY, wire))
                .getMessage().contains("采购订单不一致"));
        verifyNoInteractions(receiving, audit);
    }

    @Test
    void preventsSplitLinesFromBypassingRemainingQuantity() {
        order();
        payload.withArray("items").add(line.deepCopy());
        assertTrue(assertThrows(IllegalArgumentException.class, () -> receiver.receive(KEY, wire)).getMessage().contains("重复"));
        line.put("supplyLineId","B");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> receiver.receive(KEY, wire)).getMessage().contains("超过"));
        verifyNoInteractions(receiving, audit);
    }

    @ParameterizedTest
    @ValueSource(strings = {"invalid", "2020-01-02", "2019-12-31"})
    void rejectsInvalidOrExpiredBatches(String date) {
        order();
        line.put("expireDate", date);
        assertThrows(IllegalArgumentException.class, () -> receiver.receive(KEY, wire));
        verifyNoInteractions(receiving, audit);
    }

    @Test
    void approvedReceiptsSumWithinUnitsOnly() {
        receipt("approved");
        Map<String,Object> box = Map.of("unit","盒","quantity",valueOf(2),"qualified_quantity",ONE,"unqualified_quantity",ONE);
        Map<String,Object> piece = Map.of("unit","个","quantity",ONE,"qualified_quantity",ONE,"unqualified_quantity",ZERO);
        when(db.queryForList(contains("FROM receiving_order_item i"), eq(9L)))
                .thenReturn(List.of(box,box)).thenReturn(List.of(box,piece));
        var single = receiver.receipt("H", KEY, "S");
        assertEquals("4", single.get("quantity"));
        assertEquals("2", single.get("qualifiedQuantity"));
        assertEquals("2", single.get("unqualifiedQuantity"));
        var mixed = receiver.receipt("H", KEY, "S");
        assertFalse(mixed.containsKey("quantity"));
        assertEquals(2, ((List<?>) mixed.get("quantities")).size());
    }
}
