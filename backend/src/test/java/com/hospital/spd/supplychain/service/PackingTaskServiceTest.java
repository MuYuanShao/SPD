package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.supplychain.PackageActionRequest;
import com.hospital.spd.supplychain.PackingTaskRequest;
import com.hospital.spd.supplychain.SupplyChainSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PackingTaskServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private SupplyChainSupport support;

    private PackingTaskService service;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(jdbcTemplate.queryForObject(
                contains("AND is_quota_managed = 1 FOR SHARE"), eq(Long.class), org.mockito.ArgumentMatchers.anyLong())).thenReturn(1L);

        lenient().when(jdbcTemplate.queryForObject(contains("FROM warehouse WHERE warehouse_id=?"), eq(Long.class), anyLong()))
                .thenReturn(1L);
        service = new PackingTaskService(jdbcTemplate, support);
        lenient().when(support.nextNo(any(DocumentKind.class)))
                .thenAnswer(invocation -> ((DocumentKind) invocation.getArgument(0)).prefix() + "20260601001");
    }

    @Test
    void mixedSuppliersMustNotShareOnePackage() {
        Map<String, Object> first = reservation(1L, 1L, 1L, BigDecimal.valueOf(4));
        Map<String, Object> second = new java.util.HashMap<>(reservation(2L, 2L, 2L, BigDecimal.valueOf(6)));
        second.put("supplierId", 2L);
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                PackingTaskService.requireCompatiblePackageSources(List.of(first, second), BigDecimal.TEN))
                .hasMessageContaining("配送商");
        PackingTaskService.requireCompatiblePackageSources(List.of(first, second), BigDecimal.valueOf(2));
    }

    @Test
    void tasksSortByCreationTimeBeforePagination() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(25L);

        service.tasks(Map.of("page", "2", "size", "10"));

        verify(jdbcTemplate).queryForList(
                contains("ORDER BY qpt.create_time DESC, qpt.task_id DESC LIMIT ? OFFSET ?"), eq(10), eq(10));
    }

    @Test
    void packageEventsSortByOccurrenceTimeBeforePagination() {
        service.packageEvents(Map.of("page", "2", "size", "10"));

        verify(jdbcTemplate).queryForList(
                contains("ORDER BY qpe.event_time DESC, qpe.event_id DESC"), eq(10), eq(10));
    }

    @Test
    void looseStockProjectionUsesRequestedPageAndCompleteCount() {
        when(jdbcTemplate.queryForObject(contains("SELECT COUNT(*) FROM ("), eq(Long.class), any(Object[].class)))
                .thenReturn(405L);
        when(jdbcTemplate.queryForList(contains("LIMIT ? OFFSET ?"), any(Object[].class)))
                .thenReturn(List.of(Map.of("productName", "纱布")));

        var result = service.packableLooseStock(Map.of("page", "3", "size", "20", "productName", "纱布"));

        assertThat(result).containsEntry("total", 405L).containsEntry("page", 3).containsEntry("size", 20);
        verify(jdbcTemplate).queryForList(contains("LIMIT ? OFFSET ?"), eq("%纱布%"), eq(20), eq(40));
        verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void createsTaskAndReservesLooseStock() throws Exception {
        mockTemplate();
        mockWarehouse();
        mockLoose(List.of(stock(200L, "A", 100)));
        when(support.nextNo(eq(DocumentKind.QUOTA_PACKING_TASK))).thenReturn("DB2026060800001");
        mockGeneratedKey(42L);

        Map<String, Object> result = service.createTask(
                new PackingTaskRequest("TP001", "MAIN", BigDecimal.valueOf(3), "remark"));

        assertThat(result).containsEntry("taskNo", "DB2026060800001");
        assertThat(result).containsEntry("requestedPackageCount", BigDecimal.valueOf(3));
        assertThat(result).containsEntry("packageCount", BigDecimal.valueOf(3));
        assertThat(result).containsEntry("plannedLooseQty", BigDecimal.valueOf(30));
        verifyReserved(200L, 30);
        verify(support).writeAudit(eq("quota_package"), eq("create_quota_pack_task"), anyLong(), anyString(), anyString());
    }

    @Test
    void previewsNewTemplateWithoutReservingStockUntilVersionIsConfirmed() {
        mockTemplate();

        var result = service.createTask(new PackingTaskRequest(
                "TP001", "MAIN", BigDecimal.valueOf(3), null, true, BigDecimal.ONE, 9L));

        assertThat(result).containsEntry("created", false).containsEntry("requiresConfirmation", true);
        assertThat(result.get("latestTemplate")).isInstanceOfSatisfying(Map.class,
                latest -> assertThat(latest).containsEntry("templateId", 10L).containsEntry("quantity", BigDecimal.TEN));
        verify(jdbcTemplate).queryForList(contains("FOR SHARE OF t"), eq("TP001"));
        verify(support, never()).nextNo(any(DocumentKind.class));
        verify(support, never()).reserveAvailableFifo(anyLong(), anyLong(), any(BigDecimal.class));
        verify(jdbcTemplate, never()).update(any(PreparedStatementCreator.class), any(KeyHolder.class));
    }

    @Test
    void previewsPartialPackingTaskWithoutWritingUntilOperatorConfirms() {
        mockTemplate();
        mockWarehouse();
        mockLoose(List.of(stock(200L, "A", 15)));
        Map<String, Object> result = service.createTask(
                new PackingTaskRequest("TP001", "MAIN", BigDecimal.valueOf(3), "partial", false, null));

        assertThat(result)
                .containsEntry("created", false)
                .containsEntry("requiresConfirmation", true)
                .containsEntry("requestedPackageCount", BigDecimal.valueOf(3))
                .containsEntry("packablePackageCount", BigDecimal.ONE);
        verify(support, never()).nextNo(eq(DocumentKind.QUOTA_PACKING_TASK));
        verify(support, never()).reserveAvailableFifo(anyLong(), anyLong(), any(BigDecimal.class));
        verify(jdbcTemplate, never()).update(any(PreparedStatementCreator.class), any(KeyHolder.class));
    }

    @Test
    void rejectsTaskCreationWhenLooseStockInsufficient() {
        mockTemplate();
        mockWarehouse();
        mockLoose(List.of(stock(200L, "A", 9)));

        assertThatThrownBy(() -> service.createTask(
                new PackingTaskRequest("TP001", "MAIN", BigDecimal.valueOf(3), null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("散货库存不足 1 包");
    }

    @Test
    void rejectsFractionalPackageCountBecauseEveryPackageNeedsOneUniqueCode() {
        assertThatThrownBy(() -> service.createTask(
                new PackingTaskRequest("TP001", "MAIN", BigDecimal.valueOf(1.5), null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("whole number");
    }

    @Test
    void confirmsTaskConsumesReservationAndGeneratesLabels() throws Exception {
        mockPackingTask("pending_confirm");
        when(jdbcTemplate.queryForList(contains("FROM quota_packing_task_reservation"), anyLong()))
                .thenReturn(List.of(reservation(BigDecimal.valueOf(20))));
        when(jdbcTemplate.queryForMap(contains("WHERE task_id = ?"), anyLong()))
                .thenReturn(Map.of("warehouseId", 1L, "productId", 100L));
        when(support.consumeLocked(anyLong(), anyLong(), anyLong(), anyLong(), any(BigDecimal.class),
                anyString(), anyString(), anyLong(), anyString())).thenReturn(99L);
        when(support.nextNo(eq(DocumentKind.QUOTA_PACKAGE_LABEL)))
                .thenReturn("D000001", "D000002");
        when(jdbcTemplate.update(contains("SET status = 'confirmed'"), eq("DB2026060800001"))).thenReturn(1);
        mockGeneratedKey(10L);

        Map<String, Object> result = service.confirmTask("DB2026060800001");

        assertThat(result).containsEntry("taskNo", "DB2026060800001");
        assertThat((List<?>) result.get("labels")).hasSize(2);
        verify(support).consumeLocked(eq(50L), eq(1L), eq(100L), eq(200L), eq(BigDecimal.valueOf(20)),
                eq("quota_pack_out"), eq("quota_packing_task"), eq(1L), anyString());
        verify(support).writeAudit(eq("quota_package"), eq("confirm_quota_pack_task"), anyLong(), anyString(), anyString());
    }

    @Test
    void confirmsTenPackagesGeneratesTenUniquePackageCodes() throws Exception {
        mockPackingTask("pending_confirm", BigDecimal.TEN, BigDecimal.valueOf(100), BigDecimal.TEN);
        when(jdbcTemplate.queryForList(contains("FROM quota_packing_task_reservation"), anyLong()))
                .thenReturn(List.of(reservation(BigDecimal.valueOf(100))));
        when(jdbcTemplate.queryForMap(contains("WHERE task_id = ?"), anyLong()))
                .thenReturn(Map.of("warehouseId", 1L, "productId", 100L));
        when(support.consumeLocked(anyLong(), anyLong(), anyLong(), anyLong(), any(BigDecimal.class),
                anyString(), anyString(), anyLong(), anyString())).thenReturn(99L);
        when(support.nextNo(eq(DocumentKind.QUOTA_PACKAGE_LABEL)))
                .thenReturn("D20260702000001", "D20260702000002", "D20260702000003", "D20260702000004",
                        "D20260702000005", "D20260702000006", "D20260702000007", "D20260702000008",
                        "D20260702000009", "D20260702000010");
        when(jdbcTemplate.update(contains("SET status = 'confirmed'"), eq("DB2026060800001"))).thenReturn(1);
        mockGeneratedKey(10L);

        Map<String, Object> result = service.confirmTask("DB2026060800001");

        List<String> labels = ((List<?>) result.get("labels")).stream()
                .map(String.class::cast)
                .toList();
        assertThat(labels)
                .hasSize(10)
                .doesNotHaveDuplicates()
                .containsExactly("D20260702000001", "D20260702000002", "D20260702000003", "D20260702000004",
                        "D20260702000005", "D20260702000006", "D20260702000007", "D20260702000008",
                        "D20260702000009", "D20260702000010");
        verify(support, times(10)).nextNo(eq(DocumentKind.QUOTA_PACKAGE_LABEL));
        verify(jdbcTemplate, times(10)).update(contains("INSERT INTO quota_package_label_source"),
                anyLong(), eq(200L), eq(BigDecimal.TEN), eq(BigDecimal.valueOf(5)), eq(1L));
    }

    @Test
    void partialConfirmationSkipsRemaindersFromOtherLots() throws Exception {
        mockTemplate();
        mockWarehouse();
        mockLoose(List.of(stock(200L, "A", 5), stock(201L, "B", 15)));
        var preview = service.createTask(new PackingTaskRequest("TP001", "MAIN", BigDecimal.valueOf(2), null));
        assertThat(preview).containsEntry("availableLooseQty", BigDecimal.valueOf(20))
                .containsEntry("packablePackageCount", BigDecimal.ONE);
        verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));
        mockGeneratedKey(42L);
        var result = service.createTask(new PackingTaskRequest("TP001", "MAIN", BigDecimal.valueOf(2), null, true, BigDecimal.ONE));
        assertThat(result).containsEntry("packageCount", BigDecimal.ONE);
        verifyReserved(201L, 10);
    }

    @Test
    void increasedCapacityCannotSilentlyExpandPartialConfirmation() {
        mockTemplate();
        mockWarehouse();
        mockLoose(List.of(stock(200L, "A", 5), stock(201L, "A", 15)));
        var result = service.createTask(new PackingTaskRequest("TP001", "MAIN", BigDecimal.valueOf(2), null, true, BigDecimal.ONE));
        assertThat(result).containsEntry("created", false).containsEntry("packablePackageCount", BigDecimal.valueOf(2));
        verify(support, never()).nextNo(any(DocumentKind.class));
    }

    @Test
    void differentLotsCannotCompleteOnePackageOnRecalculation() {
        mockPackingTask("pending_confirm");
        mockLoose(List.of(stock(200L, "A", 5), stock(201L, "B", 15)));
        assertThat(service.recalculateTask("DB2026060800001")).containsEntry("status", "need_recalculate");
        verify(jdbcTemplate, never()).update(contains("UPDATE inventory_balance"), any(Object[].class));
    }

    @Test
    void receivingPreviewSplitsSameLotAcrossBalancesAndSkipsOtherRemainders() {
        mockPackingTask("pending_confirm");
        mockLoose(List.of(stock(200L, "A", 4), stock(201L, "B", 8), stock(202L, "A", 7)));
        assertThat(service.receivingLooseStock("R1", "DB2026060800001"))
                .extracting(row -> row.get("packableQty"))
                .containsExactly(BigDecimal.valueOf(4), BigDecimal.ZERO, BigDecimal.valueOf(6));
        verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void receivingReservesOnlyRequiredQuantitiesAcrossLocationsOfSameBatch() {
        mockPackingTask("pending_confirm");
        var first = stock(200L, "A", 4);
        var second = stock(200L, "A", 8);
        first.put("balanceId", 301L);
        second.put("balanceId", 302L);
        mockLoose(List.of(first, second));
        when(jdbcTemplate.queryForObject(contains("SELECT reserved_loose_qty"), eq(BigDecimal.class), anyLong()))
                .thenReturn(BigDecimal.valueOf(30));
        assertThat(service.allocateFromReceiving("DB2026060800001", "R1", BigDecimal.TEN))
                .containsEntry("allocatedQty", BigDecimal.TEN);
        verify(jdbcTemplate).queryForList(contains("bal.location_id IS NULL OR slot.location_id IS NOT NULL"), eq("R1"));
        verify(jdbcTemplate, times(2)).update(contains("UPDATE inventory_balance"), any(Object[].class));
        for (long balanceId : List.of(301L, 302L)) {
            BigDecimal qty = BigDecimal.valueOf(balanceId == 301L ? 4 : 6);
            verify(jdbcTemplate).update(contains("WHERE balance_id = ? AND batch_id = ? AND available_qty >= ?"),
                    eq(qty), eq(qty), eq(balanceId), eq(200L), eq(qty));
        }
    }

    @Test
    void receivingAllocatesWholePackagesPerLotOnly() {
        mockPackingTask("pending_confirm");
        mockLoose(List.of(stock(200L, "A", 5), stock(201L, "B", 15)));
        assertThatThrownBy(() -> service.allocateFromReceiving("DB2026060800001", "R1", BigDecimal.valueOf(20)))
                .hasMessageContaining("不能跨批");
        verify(jdbcTemplate, never()).update(contains("UPDATE inventory_balance"), any(Object[].class));
        when(jdbcTemplate.queryForObject(contains("SELECT reserved_loose_qty"), eq(BigDecimal.class), anyLong()))
                .thenReturn(BigDecimal.valueOf(30));
        assertThat(service.allocateFromReceiving("DB2026060800001", "R1", null))
                .containsEntry("allocatedQty", BigDecimal.TEN);
        verifyReserved(201L, 10);
    }

    @Test
    void missingLotsCannotCombineDifferentSystemBatches() {
        mockTemplate();
        mockWarehouse();
        mockLoose(List.of(stock(200L, "", 5), stock(201L, "", 5)));
        assertThatThrownBy(() -> service.createTask(new PackingTaskRequest("TP001", "MAIN", BigDecimal.ONE, null)))
                .hasMessageContaining("生产批号");
    }

    @Test
    void rejectsOldMixedLotReservationsBeforeConsumption() {
        mockPackingTask("pending_confirm");
        var second = new java.util.HashMap<>(reservation(2L, 51L, 201L, BigDecimal.valueOf(15)));
        second.put("productionBatchNo", "B");
        when(jdbcTemplate.queryForList(contains("FROM quota_packing_task_reservation"), anyLong()))
                .thenReturn(List.of(reservation(1L, 50L, 200L, BigDecimal.valueOf(5)), second));
        assertThatThrownBy(() -> service.confirmTask("DB2026060800001")).hasMessageContaining("生产批号");
        verify(support, never()).consumeLocked(anyLong(), anyLong(), anyLong(), anyLong(), any(BigDecimal.class),
                anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void confirmsSameProductionLotAcrossDifferentSystemBatches() throws Exception {
        mockPackingTask("pending_confirm");
        when(jdbcTemplate.queryForList(contains("FROM quota_packing_task_reservation"), anyLong()))
                .thenReturn(List.of(
                        reservation(1L, 50L, 200L, BigDecimal.valueOf(5)),
                        reservation(2L, 51L, 201L, BigDecimal.valueOf(15))));
        when(jdbcTemplate.queryForMap(contains("WHERE task_id = ?"), anyLong()))
                .thenReturn(Map.of("warehouseId", 1L, "productId", 100L));
        when(support.consumeLocked(anyLong(), anyLong(), anyLong(), anyLong(), any(BigDecimal.class),
                anyString(), anyString(), anyLong(), anyString())).thenReturn(99L);
        when(support.nextNo(eq(DocumentKind.QUOTA_PACKAGE_LABEL)))
                .thenReturn("D000001", "D000002");
        when(jdbcTemplate.update(contains("SET status = 'confirmed'"), eq("DB2026060800001"))).thenReturn(1);
        mockGeneratedKey(10L);

        service.confirmTask("DB2026060800001");

        verify(jdbcTemplate).update(contains("INSERT INTO quota_package_label_source"),
                anyLong(), eq(200L), eq(BigDecimal.valueOf(5)), eq(BigDecimal.valueOf(5)), eq(1L));
        verify(jdbcTemplate).update(contains("INSERT INTO quota_package_label_source"),
                anyLong(), eq(201L), eq(BigDecimal.valueOf(5)), eq(BigDecimal.valueOf(5)), eq(1L));
        verify(jdbcTemplate).update(contains("INSERT INTO quota_package_label_source"),
                anyLong(), eq(201L), eq(BigDecimal.TEN), eq(BigDecimal.valueOf(5)), eq(1L));
        verify(jdbcTemplate, never()).update(contains("INSERT INTO quota_package_label_source"),
                anyLong(), eq(200L), eq(BigDecimal.valueOf(2.5)), any(), eq(1L));
    }

    @Test
    void preventsConfirmingNonPendingTask() {
        mockPackingTask("confirmed");

        assertThatThrownBy(() -> service.confirmTask("DB2026060800001"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("只有待确认的打包任务可以确认");
    }

    @Test
    void rejectsTwoReservationsCountingTheSameLockedQuantityTwice() {
        mockPackingTask("pending_confirm");
        when(jdbcTemplate.queryForList(contains("FROM quota_packing_task_reservation"), anyLong()))
                .thenReturn(List.of(reservation(1L, 50L, 200L, BigDecimal.TEN),
                        reservation(2L, 50L, 200L, BigDecimal.TEN)));
        assertThatThrownBy(() -> service.confirmTask("DB2026060800001"))
                .hasMessageContaining("预占散货未锁定");
        verify(support, never()).consumeLocked(anyLong(), anyLong(), anyLong(), anyLong(), any(BigDecimal.class),
                anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void rejectsConfirmWhenReservedStockIsNotFullyLocked() {
        mockPackingTask("pending_confirm");
        when(jdbcTemplate.queryForList(contains("FROM quota_packing_task_reservation"), anyLong()))
                .thenReturn(List.of(reservation(BigDecimal.valueOf(20), BigDecimal.ZERO)));

        assertThatThrownBy(() -> service.confirmTask("DB2026060800001"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("预占散货未锁定");
        verify(support, never()).consumeLocked(anyLong(), anyLong(), anyLong(), anyLong(), any(BigDecimal.class),
                anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void rejectsConfirmWhenReservationDoesNotCoverPlannedQuantity() {
        mockPackingTask("pending_confirm");
        when(jdbcTemplate.queryForList(contains("FROM quota_packing_task_reservation"), anyLong()))
                .thenReturn(List.of(reservation(BigDecimal.TEN)));

        assertThatThrownBy(() -> service.confirmTask("DB2026060800001"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("预占明细不完整");
        verify(support, never()).consumeLocked(anyLong(), anyLong(), anyLong(), anyLong(), any(BigDecimal.class),
                anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void cancelsPendingTaskAndReleasesReservations() {
        mockPackingTask("pending_confirm");
        when(jdbcTemplate.queryForList(contains("FROM quota_packing_task_reservation"), anyLong()))
                .thenReturn(List.of(reservation(BigDecimal.TEN)));
        when(jdbcTemplate.update(contains("status = 'cancelled'"), any(), anyLong())).thenReturn(1);

        Map<String, Object> result = service.cancelTask("DB2026060800001", new PackageActionRequest("cancel"));

        assertThat(result).containsEntry("status", "cancelled");
        verify(support).releaseLockedToAvailable(eq(50L), eq(BigDecimal.TEN));
        verify(support).writeAudit(eq("quota_package"), eq("cancel_quota_pack_task"), anyLong(), anyString(), anyString());
    }

    @Test
    void terminatesPendingTaskAndReleasesReservations() {
        mockPackingTask("pending_confirm");
        when(jdbcTemplate.queryForList(contains("FROM quota_packing_task_reservation"), anyLong()))
                .thenReturn(List.of(reservation(BigDecimal.valueOf(20))));

        Map<String, Object> result = service.terminateTask("DB2026060800001", new PackageActionRequest("terminate"));

        assertThat(result).containsEntry("status", "terminated");
        assertThat(result).containsEntry("restoredLooseQty", BigDecimal.valueOf(20));
        verify(support).releaseLockedToAvailable(eq(50L), eq(BigDecimal.valueOf(20)));
        verify(support).writeAudit(eq("quota_package"), eq("terminate_quota_pack_task"), anyLong(), anyString(), anyString());
    }

    @Test
    void terminatesConfirmedTaskAndRestoresLabelSourcesToLooseStock() {
        mockPackingTask("confirmed");
        when(jdbcTemplate.queryForList(
                argThat(sql -> sql.contains("FROM quota_package_label") && sql.contains("WHERE task_id")),
                anyLong()))
                .thenReturn(List.of(
                        Map.of("labelId", 10L, "labelNo", "D000001", "status", "pending_print",
                                "packageQuantity", BigDecimal.TEN, "warehouseId", 1L, "productId", 100L),
                        Map.of("labelId", 11L, "labelNo", "D000002", "status", "available",
                                "packageQuantity", BigDecimal.TEN, "warehouseId", 1L, "productId", 100L)
                ));
        when(jdbcTemplate.queryForList(contains("FROM quota_package_label_source"), anyLong()))
                .thenReturn(
                        List.of(Map.of("batchId", 200L, "sourceQty", BigDecimal.TEN, "warehouseId", 1L, "batchProductId", 100L)),
                        List.of(Map.of("batchId", 201L, "sourceQty", BigDecimal.TEN, "warehouseId", 1L, "batchProductId", 100L))
                );
        when(jdbcTemplate.queryForMap(contains("WHERE qpl.label_id = ?"), eq(10L)))
                .thenReturn(Map.of("traceCodeId", 110L));
        when(jdbcTemplate.queryForMap(contains("WHERE qpl.label_id = ?"), eq(11L)))
                .thenReturn(Map.of("traceCodeId", 111L));

        Map<String, Object> result = service.terminateTask("DB2026060800001", new PackageActionRequest("terminate"));

        assertThat(result).containsEntry("status", "terminated");
        assertThat(result).containsEntry("restoredLooseQty", BigDecimal.valueOf(20));
        verify(support).receiveAvailable(eq(1L), eq(100L), eq(200L), eq(BigDecimal.TEN),
                eq("quota_terminate_in"), eq("quota_packing_task"), eq(1L), eq("terminate"));
        verify(support).receiveAvailable(eq(1L), eq(100L), eq(201L), eq(BigDecimal.TEN),
                eq("quota_terminate_in"), eq("quota_packing_task"), eq(1L), eq("terminate"));
        for (long traceId : List.of(110L, 111L)) {
            verify(jdbcTemplate).update(contains("UPDATE udi_trace_code"), eq("unpacked"), eq("void"),
                    isNull(), isNull(), anyString(), eq("打包任务终止自动解包"), eq(traceId));
            verify(jdbcTemplate).update(contains("INSERT INTO udi_trace_event"), eq(traceId), anyString(),
                    eq("quota_unpack"), eq("打包任务终止自动解包"), eq("DB2026060800001"),
                    isNull(), isNull(), anyString(), eq("terminate"), eq(30));
        }
        verify(support).writeAudit(eq("quota_package"), eq("terminate_quota_pack_task"), anyLong(), anyString(), anyString());
    }

    @Test
    void recalculatesPendingTaskReservation() {
        mockPackingTask("pending_confirm");
        when(jdbcTemplate.queryForList(contains("FROM quota_packing_task_reservation"), anyLong())).thenReturn(List.of());
        mockLoose(List.of(stock(200L, "A", 100)));

        Map<String, Object> result = service.recalculateTask("DB2026060800001");

        assertThat(result).containsEntry("reservedLooseQty", BigDecimal.valueOf(20));
        verifyReserved(200L, 20);
        verify(support).writeAudit(eq("quota_package"), eq("recalculate_quota_pack_task"), anyLong(), anyString(), anyString());
    }

    @Test
    void returnsTaskReservations() {
        when(jdbcTemplate.queryForList(contains("SELECT task_id FROM quota_packing_task"), eq(Long.class), anyString()))
                .thenReturn(List.of(1L));
        when(jdbcTemplate.queryForList(contains("FROM quota_packing_task_reservation"), anyLong()))
                .thenReturn(List.of(Map.of("reservationId", 1L, "reservedQty", BigDecimal.TEN)));

        List<Map<String, Object>> result = service.taskReservations("DB2026060800001");

        assertThat(result).hasSize(1);
    }

    @Test
    void filtersLabelHistoryByWarehouseIncludingConsumedAndSettled() {
        service.labels(Map.of("warehouseId","91"));

        List<String> sqlCalls = mockingDetails(jdbcTemplate).getInvocations().stream()
                .map(invocation -> String.valueOf(invocation.getRawArguments()[0]))
                .toList();
        assertThat(sqlCalls)
                .hasSize(2)
                .allMatch(sql -> sql.contains("qpl.warehouse_id = ?") && !sql.contains("qpl.status NOT IN"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "  包装破损\nQC checked  "})
    void unpacksAvailableLabelBackToLooseStock(String inputRemark) {
        String expectedRemark = inputRemark == null || inputRemark.isBlank() ? null : inputRemark.trim();
        when(jdbcTemplate.queryForMap(contains("WHERE label_no = ?"), anyString()))
                .thenReturn(Map.of("labelId", 10L, "status", "available", "warehouseId", 1L,
                        "productId", 100L, "packageQuantity", BigDecimal.TEN));
        when(jdbcTemplate.queryForList(contains("FROM quota_package_label_source"), anyLong()))
                .thenReturn(List.of(Map.of("batchId", 200L, "sourceQty", BigDecimal.TEN, "warehouseId", 1L, "batchProductId", 100L)));
        when(support.receiveAvailable(anyLong(), anyLong(), anyLong(), any(BigDecimal.class),
                anyString(), anyString(), anyLong(), nullable(String.class))).thenReturn(99L);

        when(jdbcTemplate.update(contains("WHERE label_id = ? AND status = ?"), eq(10L), eq("available"))).thenReturn(1);
        Map<String, Object> result = service.unpack("D000001", inputRemark == null ? null : new PackageActionRequest(inputRemark));

        assertThat(result)
                .containsEntry("status", "void")
                .containsEntry("restoredLooseQty", BigDecimal.TEN);
        verify(jdbcTemplate).queryForMap(contains("FOR UPDATE"), eq("D000001"));
        verify(support).receiveAvailable(eq(1L), eq(100L), eq(200L), eq(BigDecimal.TEN),
                eq("quota_unpack_in"), eq("quota_package_label"), eq(10L), eq(expectedRemark));
        verify(support).writePackageEvent(eq(jdbcTemplate), eq(10L),
                eq("unpack_to_loose"), eq("available"), eq("void"), eq(BigDecimal.TEN), eq(expectedRemark));
        verify(jdbcTemplate).update(contains("WHERE label_id = ? AND status = ?"), eq(10L), eq("available"));
        verify(support).writeAudit(eq("quota_package"), eq("unpack_quota_label"), eq(10L), eq("D000001"), eq(expectedRemark));
    }

    @Test
    void printsPendingLabelAndMakesItAvailable() {
        when(jdbcTemplate.queryForMap(contains("WHERE label_no = ?"), anyString()))
                .thenReturn(Map.of("labelId", 10L, "status", "pending_print",
                        "packageQuantity", BigDecimal.TEN, "printCount", 0));

        Map<String, Object> result = service.printLabel("D000001");

        assertThat(result)
                .containsEntry("labelNo", "D000001")
                .containsEntry("status", "available")
                .containsEntry("printCount", 1);
        verify(jdbcTemplate).queryForMap(contains("FOR UPDATE"), eq("D000001"));
        verify(jdbcTemplate).update(contains("SET status = 'available', print_count = print_count + 1"),
                eq(10L));
        verify(support).writeAudit(eq("quota_package"), eq("print_quota_label"), eq(10L), eq("D000001"), anyString());
    }

    @Test
    void reprintsAvailableLabelAndIncrementsPrintCount() {
        when(jdbcTemplate.queryForMap(contains("WHERE label_no = ?"), anyString()))
                .thenReturn(Map.of("labelId", 10L, "status", "available",
                        "packageQuantity", BigDecimal.TEN, "printCount", 2));

        Map<String, Object> result = service.printLabel("D000001");

        assertThat(result)
                .containsEntry("status", "available")
                .containsEntry("printCount", 3);
        verify(jdbcTemplate).queryForMap(contains("FOR UPDATE"), eq("D000001"));
        verify(jdbcTemplate).update(contains("print_count = print_count + 1"), eq(10L));
    }

    @Test
    void rejectsPrintingVoidedLabel() {
        when(jdbcTemplate.queryForMap(contains("WHERE label_no = ?"), anyString()))
                .thenReturn(Map.of("labelId", 10L, "status", "void",
                        "packageQuantity", BigDecimal.TEN, "printCount", 1));

        assertThatThrownBy(() -> service.printLabel("D000001"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("定数包标签可以打印");
        verify(jdbcTemplate, never()).update(contains("print_count = print_count + 1"), anyLong());
    }

    @ParameterizedTest
    @ValueSource(strings = {"zero", "negative", "foreignBatch", "missingBatch", "otherWarehouse", "short", "excess"})
    void refusesInvalidSourcesBeforeAnyStockEvent(String damage) {
        when(jdbcTemplate.queryForMap(contains("WHERE label_no = ?"), eq("BAD")))
                .thenReturn(Map.of("labelId", 1L, "status", "available", "warehouseId", 2L,
                        "productId", 7L, "packageQuantity", BigDecimal.TEN));
        var source = new java.util.HashMap<String,Object>();
        source.put("batchId", 3L);
        source.put("warehouseId", "otherWarehouse".equals(damage) ? 9L : 2L);
        if (!"missingBatch".equals(damage)) source.put("batchProductId", "foreignBatch".equals(damage) ? 8L : 7L);
        source.put("sourceQty", switch (damage) {
            case "zero" -> BigDecimal.ZERO;
            case "negative" -> BigDecimal.ONE.negate();
            case "short" -> BigDecimal.valueOf(9);
            case "excess" -> BigDecimal.valueOf(12);
            default -> BigDecimal.TEN;
        });
        when(jdbcTemplate.queryForList(contains("FROM quota_package_label_source"),eq(1L))).thenReturn(List.of(source));
        assertThatThrownBy(() -> service.unpack("BAD", null)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(support);
        verify(jdbcTemplate,never()).update(anyString(),any(Object[].class));
    }

    private Map<String, Object> stock(long batchId, String lot, long quantity) {
        var row = new java.util.HashMap<>(reservation(1L, batchId, batchId, BigDecimal.valueOf(quantity)));
        row.put("productionBatchNo", lot);
        row.put("availableQty", BigDecimal.valueOf(quantity));
        row.put("productId", 100L);
        row.put("warehouseId", 1L);
        return row;
    }

    private void mockLoose(List<Map<String, Object>> rows) {
        when(jdbcTemplate.queryForList(contains("FROM inventory_balance bal"), eq(1L), eq(100L))).thenReturn(rows);
        when(jdbcTemplate.queryForList(contains("FROM receiving_order ro"), eq("R1"))).thenReturn(rows);
        when(jdbcTemplate.update(contains("UPDATE inventory_balance"), any(Object[].class))).thenReturn(1);
    }

    private void verifyReserved(long batchId, long quantity) {
        BigDecimal qty = BigDecimal.valueOf(quantity);
        verify(jdbcTemplate).update(contains("UPDATE inventory_balance"), eq(qty), eq(qty), eq(batchId), eq(batchId), eq(qty));
        verify(jdbcTemplate, times(1)).update(contains("INSERT INTO quota_packing_task_reservation"), any(Object[].class));
    }

    private void mockTemplate() {
        when(jdbcTemplate.queryForList(contains("FROM quota_package_template"), anyString()))
                .thenReturn(List.of(Map.of(
                        "templateId", 10L,
                        "templateCode", "TP001",
                        "templateName", "Template",
                        "productId", 100L,
                        "quantity", BigDecimal.TEN,
                        "unit", "piece"
                )));
    }

    private void mockWarehouse() {
        when(jdbcTemplate.queryForList(contains("FROM warehouse"), eq(Long.class), anyString()))
                .thenReturn(List.of(1L));
    }

    private void mockPackingTask(String status) {
        mockPackingTask(status, BigDecimal.valueOf(2), BigDecimal.valueOf(20), BigDecimal.TEN);
    }

    private void mockPackingTask(String status, BigDecimal packageCount, BigDecimal plannedLooseQty,
                                 BigDecimal packageQuantity) {
        when(jdbcTemplate.queryForList(contains("WHERE task_no = ?"), anyString()))
                .thenReturn(List.of(Map.of(
                        "taskId", 1L,
                        "taskNo", "DB2026060800001",
                        "status", status,
                        "templateId", 10L,
                        "warehouseId", 1L,
                        "productId", 100L,
                        "packageCount", packageCount,
                        "packageQuantity", packageQuantity,
                        "plannedLooseQty", plannedLooseQty,
                        "reservedLooseQty", plannedLooseQty
                )));
    }

    private Map<String, Object> reservation(BigDecimal qty) {
        return reservation(qty, qty);
    }

    private Map<String, Object> reservation(BigDecimal qty, BigDecimal lockedQty) {
        return reservation(1L, 50L, 200L, qty, lockedQty);
    }

    private Map<String, Object> reservation(Long reservationId, Long balanceId, Long batchId, BigDecimal qty) {
        return reservation(reservationId, balanceId, batchId, qty, qty);
    }

    private Map<String, Object> reservation(Long reservationId, Long balanceId, Long batchId,
                                            BigDecimal qty, BigDecimal lockedQty) {
        return Map.of(
                "reservationId", reservationId,
                "balanceId", balanceId,
                "batchId", batchId,
                "reservedQty", qty,
                "supplierId", 1L, "ownershipType", "hospital_owned", "settlementMode", "purchase_in",
                "productionBatchNo", "A",
                "lockedQty", lockedQty,
                "unitPrice", BigDecimal.valueOf(5)
        );
    }

    private void mockGeneratedKey(Long key) throws Exception {
        doAnswer(invocation -> {
            KeyHolder keyHolder = invocation.getArgument(1);
            Field keyListField = GeneratedKeyHolder.class.getDeclaredField("keyList");
            keyListField.setAccessible(true);
            keyListField.set(keyHolder, List.of(Map.of("GENERATED_KEY", key)));
            return 1;
        }).when(jdbcTemplate).update(any(PreparedStatementCreator.class), any(KeyHolder.class));
    }
}
