package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.service.InventoryEventCommand;
import com.hospital.spd.common.service.InventoryEventService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InventoryMovementServiceTest {

    @org.junit.jupiter.api.BeforeEach
    void noCompletePackagesUnlessExplicitlySeeded() {
        org.mockito.Mockito.lenient().when(jdbcTemplate.queryForList(
                contains("FROM quota_package_label"), org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(List.of());
    }

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private InventoryEventService inventoryEventService;

    @Test
    void expiredLooseStockCanBeWrittenOffButCannotBeIssuedForConsumption() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        when(jdbcTemplate.queryForList(contains("FROM inventory_balance"), eq(1L), eq(2L))).thenAnswer(call ->
                ((String) call.getArgument(0)).contains("expire_date >= CURRENT_DATE") ? List.of() : List.of(balance()));
        when(jdbcTemplate.update(contains("available_qty = available_qty -"), any(), any(), any())).thenReturn(1);
        when(jdbcTemplate.queryForObject(contains("SELECT available_qty"), eq(BigDecimal.class), eq(10L))).thenReturn(BigDecimal.ZERO);
        when(inventoryEventService.record(any())).thenReturn(99L);
        assertThatThrownBy(() -> service.consumeAvailableFifo(1L, 2L, BigDecimal.TEN,
                "department_consumption_out", "department_consumption", 1L, "expired"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(service.consumeAvailableFifo(1L, 2L, BigDecimal.TEN,
                "stocktaking_loss", "inventory_stocktaking", 2L, "expired writeoff"))
                .hasSize(1);
        verify(inventoryEventService).record(any());
    }

    @Test
    void cannotConsumeSignedPackageAsLooseStockAndLeavesBalancesUntouched() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        when(jdbcTemplate.queryForList(contains("FROM quota_package_label"), eq(1L), eq(2L)))
                .thenReturn(List.of(Map.of("batchId", 20L, "reservedQty", BigDecimal.TEN)));
        when(jdbcTemplate.queryForList(contains("FROM inventory_balance"), eq(1L), eq(2L)))
                .thenReturn(List.of(balance()));

        assertThatThrownBy(() -> service.consumeAvailableFifo(1L, 2L, BigDecimal.ONE,
                "department_consumption_out", "department_consumption", 99L, "test"))
                .isInstanceOf(IllegalArgumentException.class);

        verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));
        verifyNoInteractions(inventoryEventService);
    }

    @Test
    void skipsFullyPackagedBatchAndConsumesLaterLooseBatchWithoutZeroEvents() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        when(jdbcTemplate.queryForList(contains("FROM quota_package_label"), eq(1L), eq(2L)))
                .thenReturn(List.of(Map.of("batchId", 20L, "reservedQty", BigDecimal.TEN)));
        when(jdbcTemplate.queryForList(contains("FROM inventory_balance"), eq(1L), eq(2L)))
                .thenReturn(List.of(balance(), balance(11L, 21L, "5", "6")));
        when(jdbcTemplate.update(contains("available_qty = available_qty -"), eq(new BigDecimal("3")), eq(11L), eq(new BigDecimal("3"))))
                .thenReturn(1);
        when(jdbcTemplate.queryForObject(contains("SELECT available_qty"), eq(BigDecimal.class), eq(11L)))
                .thenReturn(new BigDecimal("2"));
        when(inventoryEventService.record(any())).thenReturn(77L);

        var deductions = service.consumeAvailableFifo(1L, 2L, new BigDecimal("3"),
                "department_consumption_out", "department_consumption", 99L, "test");
        /* 【eventId 口径】扣减记录必须带回本次写入的库存事件号：
           OperationalConsumptionModule / OperationalDeliveryModule 依赖
           deduction.eventId() 落库存事件溯源列（inventory_issue_event_id、
           spd_delivery_batch.source_event_id），所以这里断言 77L 而不是 null。 */
        assertThat(deductions).containsExactly(new InventoryMovementService.InventoryDeduction(
                21L, new BigDecimal("3"), new BigDecimal("6"), 77L));
        verify(jdbcTemplate, never()).update(contains("available_qty = available_qty -"), any(), eq(10L), any());
        verify(inventoryEventService).record(any());
    }

    @Test
    void consumesOnlyLooseRemainderAcrossBatchesWhilePreservingCompletePackage() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        when(jdbcTemplate.queryForList(contains("FROM quota_package_label"), eq(1L), eq(2L)))
                .thenReturn(List.of(Map.of("batchId", 20L, "reservedQty", BigDecimal.TEN)));
        when(jdbcTemplate.queryForList(contains("FROM inventory_balance"), eq(1L), eq(2L)))
                .thenReturn(List.of(balance(10L, 20L, "12", "5"), balance(11L, 21L, "3", "6")));
        when(jdbcTemplate.update(contains("available_qty = available_qty -"), any(), any(), any())).thenReturn(1);
        when(jdbcTemplate.queryForObject(contains("SELECT available_qty"), eq(BigDecimal.class), eq(10L)))
                .thenReturn(BigDecimal.TEN);
        when(jdbcTemplate.queryForObject(contains("SELECT available_qty"), eq(BigDecimal.class), eq(11L)))
                .thenReturn(BigDecimal.ONE);
        when(inventoryEventService.record(any())).thenReturn(77L, 78L);

        var deductions = service.consumeAvailableFifo(1L, 2L, new BigDecimal("4"),
                "department_consumption_out", "department_consumption", 99L, "test");

        assertThat(deductions).extracting(InventoryMovementService.InventoryDeduction::quantity)
                .containsExactly(new BigDecimal("2"), new BigDecimal("2"));
        verify(jdbcTemplate).update(contains("available_qty >= ?"), eq(new BigDecimal("2")), eq(10L), eq(new BigDecimal("2")));
    }

    @Test
    void shouldReceiveIntoNullLocationBalanceAndRecordEvent() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        BigDecimal quantity = new BigDecimal("4.0000");
        BigDecimal qtyAfter = new BigDecimal("14.0000");
        Map<String, Object> balance = new HashMap<>();
        balance.put("balanceId", 10L);
        balance.put("availableQty", qtyAfter);
        when(jdbcTemplate.update(contains("ON DUPLICATE KEY UPDATE"), eq(1L), eq(2L), eq(20L), eq(quantity)))
                .thenReturn(1);
        when(jdbcTemplate.queryForMap(anyString(), eq(1L), eq(2L), eq(20L))).thenReturn(balance);
        when(inventoryEventService.record(any(InventoryEventCommand.class))).thenReturn(77L);

        Long eventId = service.receiveAvailable(1L, 2L, 20L, quantity,
                "purchase_receive_in", "receiving_order", 99L, "receive approved");

        assertThat(eventId).isEqualTo(77L);
        ArgumentCaptor<String> balanceSql = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).queryForMap(balanceSql.capture(), eq(1L), eq(2L), eq(20L));
        assertThat(balanceSql.getValue()).contains("location_id IS NULL").contains("FOR UPDATE");
        verify(jdbcTemplate).update("UPDATE inventory_balance SET last_event_id = ? WHERE balance_id = ?",
                77L, 10L);
    }

    @Test
    void shouldLockFifoRowsAndDeductWithNonNegativeGuard() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        BigDecimal requestedQty = new BigDecimal("3.0000");
        BigDecimal qtyAfter = new BigDecimal("7.0000");
        when(jdbcTemplate.queryForList(contains("FROM inventory_balance"), eq(1L), eq(2L))).thenReturn(List.of(balance()));
        when(jdbcTemplate.update(contains("available_qty = available_qty -"), eq(requestedQty), eq(10L), eq(requestedQty)))
                .thenReturn(1);
        when(jdbcTemplate.queryForObject(contains("SELECT available_qty"), eq(BigDecimal.class), eq(10L)))
                .thenReturn(qtyAfter);
        when(inventoryEventService.record(any(InventoryEventCommand.class))).thenReturn(77L);

        List<InventoryMovementService.InventoryDeduction> deductions = service.consumeAvailableFifo(
                1L, 2L, requestedQty, "delivery_out", "delivery_order", 99L, "sign delivery");

        assertThat(deductions).containsExactly(new InventoryMovementService.InventoryDeduction(
                20L, requestedQty, new BigDecimal("5.0000"), 77L));
        ArgumentCaptor<String> fifoSql = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, org.mockito.Mockito.times(2)).queryForList(fifoSql.capture(), eq(1L), eq(2L));
        assertThat(fifoSql.getAllValues()).allSatisfy(sql -> assertThat(sql).contains("FOR UPDATE"));
        verify(jdbcTemplate).update(contains("available_qty >= ?"), eq(requestedQty), eq(10L), eq(requestedQty));
        verify(jdbcTemplate).update("UPDATE inventory_balance SET last_event_id = ? WHERE balance_id = ?", 77L, 10L);
    }

    @Test
    void shouldDeleteBalanceAfterFullAvailableStockConsumption() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        BigDecimal quantity = new BigDecimal("10.0000");
        when(jdbcTemplate.queryForList(contains("FROM inventory_balance"), eq(1L), eq(2L))).thenReturn(List.of(balance()));
        when(jdbcTemplate.update(contains("available_qty = available_qty -"), eq(quantity), eq(10L), eq(quantity)))
                .thenReturn(1);
        when(jdbcTemplate.queryForObject(contains("SELECT available_qty"), eq(BigDecimal.class), eq(10L)))
                .thenReturn(BigDecimal.ZERO);
        when(inventoryEventService.record(any(InventoryEventCommand.class))).thenReturn(77L);
        when(jdbcTemplate.update(contains("DELETE FROM inventory_balance"), eq(10L))).thenReturn(1);

        service.consumeAvailableFifo(
                1L, 2L, quantity, "delivery_out", "delivery_order", 99L, "sign delivery");

        verify(jdbcTemplate).update(contains("available_qty = 0"), eq(10L));
    }

    @Test
    void shouldRejectConcurrentDeductionThatWouldOverdrawBalance() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        BigDecimal requestedQty = new BigDecimal("3.0000");
        when(jdbcTemplate.queryForList(contains("FROM inventory_balance"), eq(1L), eq(2L))).thenReturn(List.of(balance()));
        when(jdbcTemplate.update(contains("available_qty = available_qty -"), eq(requestedQty), eq(10L), eq(requestedQty)))
                .thenReturn(0);

        assertThatThrownBy(() -> service.consumeAvailableFifo(
                1L, 2L, requestedQty, "delivery_out", "delivery_order", 99L, "sign delivery"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能扣减为负数");

        verifyNoInteractions(inventoryEventService);
    }

    @Test
    void shouldDeductAcrossFifoBatchesAndRecordEachMovement() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        Map<String, Object> first = balance(10L, 20L, "2.0000", "5.0000");
        Map<String, Object> second = balance(11L, 21L, "5.0000", "6.0000");
        BigDecimal requestedQty = new BigDecimal("4.0000");
        BigDecimal firstQty = new BigDecimal("2.0000");
        BigDecimal secondQty = new BigDecimal("2.0000");
        when(jdbcTemplate.queryForList(contains("FROM inventory_balance"), eq(1L), eq(2L))).thenReturn(List.of(first, second));
        when(jdbcTemplate.update(contains("available_qty = available_qty -"), any(), any(), any()))
                .thenReturn(1);
        when(jdbcTemplate.queryForObject(contains("SELECT available_qty"), eq(BigDecimal.class), eq(10L)))
                .thenReturn(BigDecimal.ZERO);
        when(jdbcTemplate.queryForObject(contains("SELECT available_qty"), eq(BigDecimal.class), eq(11L)))
                .thenReturn(new BigDecimal("3.0000"));
        when(inventoryEventService.record(any(InventoryEventCommand.class))).thenReturn(77L, 78L);

        List<InventoryMovementService.InventoryDeduction> deductions = service.consumeAvailableFifo(
                1L, 2L, requestedQty, "delivery_out", "delivery_order", 99L, "sign delivery");

        assertThat(deductions).containsExactly(
                new InventoryMovementService.InventoryDeduction(20L, firstQty, new BigDecimal("5.0000"), 77L),
                new InventoryMovementService.InventoryDeduction(21L, secondQty, new BigDecimal("6.0000"), 78L));
        ArgumentCaptor<InventoryEventCommand> events = ArgumentCaptor.forClass(InventoryEventCommand.class);
        verify(inventoryEventService, org.mockito.Mockito.times(2)).record(events.capture());
        assertThat(events.getAllValues()).extracting(InventoryEventCommand::batchId).containsExactly(20L, 21L);
        assertThat(events.getAllValues()).extracting(InventoryEventCommand::quantityChange)
                .containsExactly(firstQty.negate(), secondQty.negate());
    }

    @Test
    void shouldRejectAggregateShortageBeforeBalanceOrEventWrites() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        when(jdbcTemplate.queryForList(contains("FROM inventory_balance"), eq(1L), eq(2L)))
                .thenReturn(List.of(balance(10L, 20L, "2.0000", "5.0000")));

        assertThatThrownBy(() -> service.consumeAvailableFifo(
                1L, 2L, new BigDecimal("3.0000"), "delivery_out", "delivery_order", 99L, "sign delivery"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能扣减为负数");

        verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));
        verifyNoInteractions(inventoryEventService);
    }

    @Test
    void shouldRejectSpecificBatchOverdrawWithoutRecordingEvent() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        when(jdbcTemplate.queryForList(anyString(), eq(1L), eq(2L), eq(20L)))
                .thenReturn(List.of(balance()));
        BigDecimal requestedQty = new BigDecimal("11.0000");
        when(jdbcTemplate.update(contains("available_qty = available_qty -"),
                eq(requestedQty), eq(10L), eq(requestedQty))).thenReturn(0);

        assertThatThrownBy(() -> service.consumeSpecificBatch(
                1L, 2L, 20L, requestedQty, "delivery_out", "delivery_order", 99L, "sign delivery"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能扣减为负数");

        verifyNoInteractions(inventoryEventService);
    }

    @Test
    void shouldRejectTransferWithinSameWarehouseBeforeInventoryAccess() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);

        assertThatThrownBy(() -> service.transferAvailableFifo(
                1L, 1L, 2L, BigDecimal.ONE, "warehouse_transfer", 99L, "same warehouse"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be different");

        verifyNoInteractions(jdbcTemplate, inventoryEventService);
    }

    @Test
    void shouldReserveAvailableStockWithNonNegativeGuard() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        BigDecimal quantity = new BigDecimal("3.0000");
        when(jdbcTemplate.queryForList(contains("FROM inventory_balance"), eq(1L), eq(2L))).thenReturn(List.of(balance()));
        when(jdbcTemplate.update(contains("locked_qty = locked_qty +"), eq(quantity), eq(quantity), eq(10L), eq(quantity)))
                .thenReturn(1);

        List<InventoryMovementService.InventoryReservation> reservations =
                service.reserveAvailableFifo(1L, 2L, quantity);

        assertThat(reservations).containsExactly(new InventoryMovementService.InventoryReservation(
                10L, 20L, quantity, new BigDecimal("5.0000")));
        verify(jdbcTemplate).update(contains("available_qty >= ?"), eq(quantity), eq(quantity), eq(10L), eq(quantity));
        verifyNoInteractions(inventoryEventService);
    }

    @Test
    void shouldRejectConcurrentReservationThatWouldOverdrawAvailableStock() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        BigDecimal quantity = new BigDecimal("3.0000");
        when(jdbcTemplate.queryForList(contains("FROM inventory_balance"), eq(1L), eq(2L))).thenReturn(List.of(balance()));
        when(jdbcTemplate.update(contains("locked_qty = locked_qty +"), eq(quantity), eq(quantity), eq(10L), eq(quantity)))
                .thenReturn(0);

        assertThatThrownBy(() -> service.reserveAvailableFifo(1L, 2L, quantity))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能扣减为负数");

        verifyNoInteractions(inventoryEventService);
    }

    @Test
    void shouldMoveRecalledStockFromAvailableToIsolatedAndRecordEvent() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        BigDecimal quantity = new BigDecimal("3.0000");
        BigDecimal qtyAfter = new BigDecimal("7.0000");
        when(jdbcTemplate.queryForList(contains("FROM inventory_balance"), eq(1L), eq(2L))).thenReturn(List.of(balance()));
        when(jdbcTemplate.update(contains("isolated_qty = isolated_qty +"),
                eq(quantity), eq(quantity), eq(10L), eq(quantity))).thenReturn(1);
        when(jdbcTemplate.queryForObject(contains("SELECT available_qty"), eq(BigDecimal.class), eq(10L)))
                .thenReturn(qtyAfter);
        when(inventoryEventService.record(any(InventoryEventCommand.class))).thenReturn(77L);

        List<InventoryMovementService.InventoryDeduction> isolated = service.isolateAvailableFifo(
                1L, 2L, quantity, "recall_event", 99L, "quality issue");

        assertThat(isolated).containsExactly(new InventoryMovementService.InventoryDeduction(
                20L, quantity, new BigDecimal("5.0000")));
        verify(jdbcTemplate).update("UPDATE inventory_balance SET last_event_id = ? WHERE balance_id = ?", 77L, 10L);
    }

    @Test
    void shouldConsumeLockedStockAndRecordEvent() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        BigDecimal quantity = new BigDecimal("3.0000");
        BigDecimal qtyAfter = new BigDecimal("7.0000");
        when(jdbcTemplate.update(contains("locked_qty = locked_qty -"), eq(quantity), eq(10L), eq(quantity)))
                .thenReturn(1);
        when(jdbcTemplate.queryForObject(contains("SELECT available_qty"), eq(BigDecimal.class), eq(10L)))
                .thenReturn(qtyAfter);
        when(inventoryEventService.record(any(InventoryEventCommand.class))).thenReturn(77L);

        Long eventId = service.consumeLocked(10L, 1L, 2L, 20L, quantity,
                "quota_pack_out", "quota_packing_task", 99L, "confirm packing");

        assertThat(eventId).isEqualTo(77L);
        verify(jdbcTemplate).update(contains("locked_qty >= ?"), eq(quantity), eq(10L), eq(quantity));
        verify(jdbcTemplate).update("UPDATE inventory_balance SET last_event_id = ? WHERE balance_id = ?", 77L, 10L);
    }

    @Test
    void shouldRejectConcurrentLockedStockOverdraw() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        BigDecimal quantity = new BigDecimal("3.0000");
        when(jdbcTemplate.update(contains("locked_qty = locked_qty -"), eq(quantity), eq(10L), eq(quantity)))
                .thenReturn(0);

        assertThatThrownBy(() -> service.consumeLocked(10L, 1L, 2L, 20L, quantity,
                "quota_pack_out", "quota_packing_task", 99L, "confirm packing"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能扣减为负数");

        verifyNoInteractions(inventoryEventService);
    }

    @Test
    void shouldReleaseLockedStockBackToAvailableWithGuard() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        BigDecimal quantity = new BigDecimal("3.0000");
        when(jdbcTemplate.update(contains("available_qty = available_qty +"), eq(quantity), eq(quantity), eq(10L), eq(quantity)))
                .thenReturn(1);

        service.releaseLockedToAvailable(10L, quantity);

        verify(jdbcTemplate).update(contains("locked_qty >= ?"), eq(quantity), eq(quantity), eq(10L), eq(quantity));
        verifyNoInteractions(inventoryEventService);
    }

    @Test
    void shouldRejectConcurrentReleaseThatWouldOverdrawLockedStock() {
        InventoryMovementService service = new InventoryMovementService(jdbcTemplate, inventoryEventService);
        BigDecimal quantity = new BigDecimal("3.0000");
        when(jdbcTemplate.update(contains("available_qty = available_qty +"), eq(quantity), eq(quantity), eq(10L), eq(quantity)))
                .thenReturn(0);

        assertThatThrownBy(() -> service.releaseLockedToAvailable(10L, quantity))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能扣减为负数");

        verifyNoInteractions(inventoryEventService);
    }

    private static Map<String, Object> balance() {
        return balance(10L, 20L, "10.0000", "5.0000");
    }

    private static Map<String, Object> balance(Long balanceId, Long batchId,
                                               String availableQty, String unitPrice) {
        Map<String, Object> row = new HashMap<>();
        row.put("balanceId", balanceId);
        row.put("batchId", batchId);
        row.put("availableQty", new BigDecimal(availableQty));
        row.put("unitPrice", new BigDecimal(unitPrice));
        return row;
    }
}
