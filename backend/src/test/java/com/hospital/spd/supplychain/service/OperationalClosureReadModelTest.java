package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.OperatorContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OperationalClosureReadModelTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    private OperationalClosureReadModel readModel;

    @Test
    void refundTestDisabledByDefault() {
        assertThatThrownBy(() -> readModel.scopedTestCharge("TEST"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        org.mockito.Mockito.verifyNoInteractions(jdbcTemplate);
    }

    @BeforeEach
    void setUp() {
        readModel = new OperationalClosureReadModel(jdbcTemplate);
    }

    @Test
    void registrationDestinationsUseTheWritingRolesDepartmentScope() {
        var self = new OperatorContext(77L, "doctor", null, List.of("ROLE_DOCTOR"), 23L,
                OperatorContext.DATA_SCOPE_ALL, List.of(new OperatorContext.RoleScope(5L, OperatorContext.DATA_SCOPE_SELF)));
        var access = new DepartmentRequisitionAccessService(jdbcTemplate, () -> self);
        when(jdbcTemplate.queryForObject(contains("sys_role_perm"), eq(Long.class), eq(77L),
                eq("department-consumption:write"))).thenReturn(1L);
        var restricted = new OperationalClosureReadModel(jdbcTemplate, access);
        restricted.consumptionOptions();
        verify(jdbcTemplate).queryForList(contains("AND d.dept_id = ?"), eq(23L));
    }

    @Test
    void menuReadGrantAlsoWorksAtTheRequisitionServiceBoundary() {
        var doctor = new OperatorContext(77L, "doctor", null, List.of("ROLE_DOCTOR"), 23L, OperatorContext.DATA_SCOPE_DEPT);
        var access = new DepartmentRequisitionAccessService(jdbcTemplate, () -> doctor);
        when(jdbcTemplate.queryForObject(contains("sys_role_perm"), eq(Long.class), eq(77L),
                eq("department-requisition:read"), eq("department-requisition"))).thenReturn(1L);
        access.requirePermission("department-requisition:read");
        assertThatThrownBy(() -> access.requirePermission("department-requisition:create"))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Test
    @DisplayName("overview returns summary counts and recent inventory events")
    void shouldReturnOverview() {
        when(jdbcTemplate.queryForObject(contains("shortage_replenishment_task"), eq(Integer.class))).thenReturn(3);
        when(jdbcTemplate.queryForObject(contains("spd_delivery_order"), eq(Integer.class))).thenReturn(5);
        when(jdbcTemplate.queryForObject(contains("department_consumption"), eq(Integer.class))).thenReturn(10);
        when(jdbcTemplate.queryForObject(contains("settlement_bill"), eq(Integer.class))).thenReturn(2);
        when(jdbcTemplate.queryForObject(contains("pda_offline_record"), eq(Integer.class))).thenReturn(8);
        when(jdbcTemplate.queryForObject(contains("cold_chain_exception"), eq(Integer.class))).thenReturn(1);
        when(jdbcTemplate.queryForObject(contains("recall_event"), eq(Integer.class))).thenReturn(2);
        when(jdbcTemplate.queryForList(contains("FROM inventory_event")))
                .thenReturn(List.of(Map.of("eventNo", "EVT001", "eventType", "delivery_out")));

        Map<String, Object> result = readModel.overview();

        assertThat(result).containsKeys("summary", "events");
        assertThat(summary(result)).containsEntry("riskEvents", 3);
        assertThat(events(result)).hasSize(1);
    }

    @Test
    @DisplayName("options returns all closure dropdown datasets")
    void shouldReturnOptions() {
        when(jdbcTemplate.queryForList(contains("FROM sys_dept"))).thenReturn(List.of(Map.of("deptName", "Surgery")));
        when(jdbcTemplate.queryForList(contains("FROM warehouse"), any(Object[].class))).thenReturn(List.of(Map.of("warehouseName", "Main")));
        var products = List.of(Map.<String, Object>of("productCode", "PC001"));
        when(jdbcTemplate.queryForList(contains("FROM product WHERE"))).thenReturn(products);
        when(jdbcTemplate.queryForList(contains("FROM inventory_balance bal"), any(Object[].class)))
                .thenReturn(List.of(Map.of("availableQty", BigDecimal.TEN)));

        Map<String, Object> result = readModel.options();

        assertThat(result).containsKeys("departments", "warehouses", "balances").containsEntry("products", products);
    }

    @Test
    @DisplayName("list returns paged rows for the requested closure type")
    void shouldReturnPagedRows() {
        when(jdbcTemplate.queryForList(contains("shortage_replenishment_task"), eq(10), eq(10)))
                .thenReturn(List.of(Map.of("bizNo", "QH001")));
        when(jdbcTemplate.queryForObject(contains("shortage_replenishment_task"), eq(Long.class), any(Object[].class)))
                .thenReturn(1L);

        Map<String, Object> page = readModel.list("shortage", Map.of("page", "2", "size", "10"));

        assertThat(rows(page)).containsExactly(Map.of("bizNo", "QH001"));
        assertThat(page).containsEntry("total", 1L);
        verify(jdbcTemplate).queryForList(
                contains("ORDER BY task.create_time DESC, task.task_id DESC LIMIT ? OFFSET ?"), eq(10), eq(10));
    }

    @Test
    void filtersShortageRowsAndCountByDepartmentAndPeriod() {
        readModel.list("shortage", Map.of("deptName", "手术室", "periodDays", "15"));

        String filters = "AND task.dept_name = ? AND task.period_days = ?";
        verify(jdbcTemplate).queryForObject(contains(filters), eq(Long.class), eq("手术室"), eq(15));
        verify(jdbcTemplate).queryForList(contains(filters), eq("手术室"), eq(15), anyInt(), anyInt());
    }

    @Test
    void filtersRecallRecordsBySourceDepartmentAndDateProduct() {
        var start = LocalDateTime.of(2026, 11, 13, 0, 0);
        var end = start.plusDays(1);
        readModel.list("recall", Map.of("dateFrom", "2026-11-13", "dateTo", "2026-11-13",
                "productName", "耗材", "productCode", "P1", "deptName", "手术室"));

        verify(jdbcTemplate).queryForObject(argThat(sql -> sql.contains("r.create_time >= ? AND r.create_time < ?")
                        && sql.contains("e.dept_name_snapshot LIKE ?") && sql.contains("warehouse_transfer_out")),
                eq(Long.class), eq(start), eq(end), eq("%耗材%"), eq("%P1%"), eq("%手术室%"));
        verify(jdbcTemplate).queryForList(argThat(sql -> sql.contains("AS sourceDepartments") && sql.contains("e.dept_name_snapshot LIKE ?")),
                eq(start), eq(end), eq("%耗材%"), eq("%P1%"), eq("%手术室%"), eq(20), eq(0));
    }

    @Test
    @DisplayName("delivery list applies record filters to rows and total")
    void shouldFilterDeliveryRecords() {
        when(jdbcTemplate.queryForObject(
                argThat(sql -> sql.contains("COUNT(*)")
                        && sql.contains("d.delivery_no LIKE ?")
                        && sql.contains("d.status = ?")
                        && sql.contains("d.create_time >= ?")
                        && sql.contains("d.create_time <= ?")),
                eq(Long.class), eq("%PS001%"), eq("picked"),
                eq("2026-08-01 00:00:00"), eq("2026-08-26 23:59:59")))
                .thenReturn(1L);
        when(jdbcTemplate.queryForList(
                argThat(sql -> sql.contains("FROM spd_delivery_order d")
                        && sql.contains("d.delivery_no LIKE ?")
                        && sql.contains("d.status = ?")
                        && sql.contains("d.delivery_id AS deliveryId")),
                eq("%PS001%"), eq("picked"),
                eq("2026-08-01 00:00:00"), eq("2026-08-26 23:59:59"), eq(20), eq(0)))
                .thenReturn(List.of(Map.of("deliveryId", 7L, "bizNo", "PS001", "status", "picked")));

        Map<String, Object> page = readModel.list("delivery", Map.of(
                "deliveryNo", "PS001",
                "status", "picked",
                "dateFrom", "2026-08-01",
                "dateTo", "2026-08-26",
                "page", "1",
                "size", "20"
        ));

        assertThat(rows(page)).singleElement().satisfies(row -> assertThat(row)
                .containsEntry("bizNo", "PS001").containsEntry("status", "picked")
                .containsEntry("labelCodes", List.of()).containsEntry("packageCount", 0L));
        assertThat(page).containsEntry("total", 1L);
    }

    @Test
    void labelFilterKeepsEveryCodeOnTheMatchingDelivery() {
        List<String> codes = IntStream.rangeClosed(1, 80)
                .mapToObj(index -> "D2026102300%04d".formatted(index)).toList();
        when(jdbcTemplate.queryForObject(contains("qpl.label_no LIKE ?"), eq(Long.class), eq("%0001%")))
                .thenReturn(1L);
        when(jdbcTemplate.queryForList(contains("AND EXISTS"), eq("%0001%"), eq(20), eq(0)))
                .thenReturn(List.of(Map.of("deliveryId", 7L, "bizNo", "PS001")));
        when(jdbcTemplate.queryForList(contains("b.recalled = 0 AND b.delivery_id IN (?)"), eq(7L)))
                .thenReturn(codes.stream().<Map<String, Object>>map(code -> Map.of("deliveryId", 7L, "labelNo", code)).toList());

        assertThat(rows(readModel.list("delivery", Map.of("labelNo", "0001")))).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("labelCodes", codes)
                        .containsEntry("labelNos", String.join(", ", codes)).containsEntry("packageCount", 80L));
    }

    @Test
    @DisplayName("cold-chain list returns exception rows from the cold chain table")
    void shouldReturnColdChainExceptionRows() {
        when(jdbcTemplate.queryForList(contains("FROM cold_chain_exception"), any(Object[].class)))
                .thenReturn(List.of(Map.of("bizNo", "CC001")));
        when(jdbcTemplate.queryForObject(contains("cold_chain_exception"), eq(Long.class), any(Object[].class)))
                .thenReturn(1L);

        Map<String, Object> page = readModel.list("cold-chain", Map.of("page", "1", "size", "20"));

        assertThat(rows(page)).containsExactly(Map.of("bizNo", "CC001"));
        assertThat(page).containsEntry("total", 1L);
    }

    @Test
    @DisplayName("red-flush list reads durable red-flush records instead of consumption rows")
    void shouldReturnRedFlushRows() {
        when(jdbcTemplate.queryForList(contains("FROM consumption_red_flush"), eq(20), eq(0)))
                .thenReturn(List.of(Map.of("bizNo", "FXH001", "sourceNo", "XH001")));
        when(jdbcTemplate.queryForObject(contains("consumption_red_flush"), eq(Long.class),
                org.mockito.ArgumentMatchers.any(Object[].class))).thenReturn(1L);

        Map<String, Object> page = readModel.list("red-flush", Map.of("page", "1", "size", "20"));

        assertThat(rows(page)).containsExactly(Map.of("bizNo", "FXH001", "sourceNo", "XH001"));
        assertThat(page).containsEntry("total", 1L);
    }

    @Test
    void redFlushFiltersByOriginalConsumptionDepartmentAndWarehouse() {
        readModel.list("red-flush", Map.of("deptCode", "D-B", "warehouseId", "20"));

        verify(jdbcTemplate).queryForObject(contains("d.dept_code = ? AND dc.warehouse_id = ?"),
                eq(Long.class), eq("D-B"), eq(20L));
        verify(jdbcTemplate).queryForList(argThat(sql -> sql.contains("d.dept_code = ? AND dc.warehouse_id = ?")
                        && sql.contains("dc.consumption_no = flush.source_consumption_no")),
                eq("D-B"), eq(20L), eq(20), eq(0));
    }

    @Test
    @DisplayName("requisition list returns order summary rows")
    void shouldReturnRequisitionOrderSummaries() {
        when(jdbcTemplate.queryForList(argThat(sql -> sql.contains("SUM(dri.quantity)")
                        && sql.contains("dr.warehouse_id")), eq(20), eq(0)))
                .thenReturn(List.of(Map.of("bizNo", "SL001", "totalQuantity", BigDecimal.TEN)));
        when(jdbcTemplate.queryForObject(contains("FROM department_requisition dr"), eq(Long.class))).thenReturn(1L);

        Map<String, Object> page = readModel.list("requisition", Map.of("page", "1", "size", "20"));

        assertThat(rows(page)).containsExactly(Map.of("bizNo", "SL001", "totalQuantity", BigDecimal.TEN));
        assertThat(page).containsEntry("total", 1L);
    }

    @Test
    void requisitionHistoryFiltersBothQueriesAndOrdersBeforePagination() {
        var start = LocalDateTime.of(2026, 11, 1, 0, 0);
        var end = LocalDateTime.of(2026, 11, 19, 0, 0);
        readModel.list("requisition", Map.of("deptName", "设备", "status", "approved",
                "dateFrom", "2026-11-01", "dateTo", "2026-11-18",
                "sort", "departmentDesc", "page", "2", "size", "20"));

        verify(jdbcTemplate).queryForObject(contains("dr.apply_time >= ? AND dr.apply_time < ?"),
                eq(Long.class), eq("%设备%"), eq("approved"), eq(start), eq(end));
        verify(jdbcTemplate).queryForList(argThat(sql -> sql.contains("dr.apply_time >= ? AND dr.apply_time < ?")
                        && sql.contains("ORDER BY sd.dept_name DESC, dr.apply_time DESC, dr.requisition_id DESC LIMIT ? OFFSET ?")),
                eq("%设备%"), eq("approved"), eq(start), eq(end), eq(20), eq(20));
    }

    @Test
    void requisitionHistoryRejectsReversedDates() {
        assertThatThrownBy(() -> readModel.list("requisition",
                Map.of("dateFrom", "2026-11-18", "dateTo", "2026-11-01")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("开始日期不能晚于结束日期");
    }

    @Test
    @DisplayName("requisition details returns catalog and amount fields")
    void shouldReturnRequisitionDetails() {
        when(jdbcTemplate.queryForList(contains("p.registration_no"), eq("SL001")))
                .thenReturn(List.of(Map.of("productCode", "PC001", "applyAmount", BigDecimal.TEN)));

        Map<String, Object> result = readModel.requisitionDetails("SL001");

        assertThat(rows(result)).containsExactly(Map.of("productCode", "PC001", "applyAmount", BigDecimal.TEN));
        assertThat(result).containsEntry("requisitionNo", "SL001");
    }

    @Test
    @DisplayName("settlement list returns item-level reconciliation details")
    void shouldReturnSettlementDetails() {
        when(jdbcTemplate.queryForList(argThat(sql -> sql.contains("sb.settlement_id AS settlementId")
                        && sql.contains("p.generic_name")
                        && sql.contains("tc.package_label_no")
                        && sql.contains("sd.finance_dept_name")
                        && sql.contains("tc.patient_name_masked")),
                eq(20), eq(0)))
                .thenReturn(List.of(Map.of(
                        "settlementId", 7L,
                        "settlementNo", "JS001",
                        "productCode", "P001",
                        "settlementAmount", BigDecimal.TEN
                )));
        var summary = Map.<String, Object>of("rowCount", 42L, "totalQuantity", BigDecimal.valueOf(130),
                "totalAmount", new BigDecimal("1250.25"), "packageCount", 2L);
        when(jdbcTemplate.queryForMap(contains("FROM settlement_bill_item sbi"), org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenReturn(summary);

        Map<String, Object> page = readModel.list("settlement", Map.of("page", "1", "size", "20"));

        assertThat(rows(page)).hasSize(1);
        assertThat(rows(page).get(0)).containsEntry("settlementNo", "JS001");
        assertThat(page).containsEntry("total", 42L).containsEntry("summary", summary);
    }

    @Test
    void settlementFiltersUsingLinkedRequisitionDateAndSortsBeforePagination() {
        var start = LocalDateTime.of(2026, 11, 1, 0, 0);
        var end = LocalDateTime.of(2026, 11, 19, 0, 0);
        readModel.list("settlement", Map.of("goodsType", "quota_package", "deptName", "设备",
                "traceCode", "TRACE", "productKeyword", "耗材",
                "dateFrom", "2026-11-01", "dateTo", "2026-11-18",
                "sort", "departmentAsc", "page", "2"));

        verify(jdbcTemplate).queryForMap(argThat(sql ->
                        sql.contains("detail.requisitionAppliedAt >= ? AND detail.requisitionAppliedAt < ?")
                         && sql.contains("detail.quotaPackageCode)")
                         && sql.contains("detail.manufacturerName, detail.registrationNo)")
                         && sql.contains("SUM(detail.settlementAmount)")
                         && sql.contains("COUNT(DISTINCT detail.packageLabelId)")),
                eq("quota_package"), eq("%设备%"), eq("%TRACE%"), eq("%耗材%"), eq(start), eq(end));
        verify(jdbcTemplate).queryForList(argThat(sql -> sql.contains("pb.label_id = qpl.label_id")
                        && sql.contains("dt.trace_code_id = sbi.trace_code_id")
                        && sql.contains("rt.trace_code_id = sbi.trace_code_id")
                        && sql.contains("ORDER BY detail.settlementDept ASC, detail.requisitionAppliedAt DESC, detail.settlementId DESC, detail.settlementItemId DESC LIMIT ? OFFSET ?")),
                eq("quota_package"), eq("%设备%"), eq("%TRACE%"), eq("%耗材%"), eq(start), eq(end), eq(20), eq(20));
    }

    @Test
    @DisplayName("high-value list returns charge details with catalog and patient filters")
    void shouldReturnHighValueChargeDetails() {
        when(jdbcTemplate.queryForObject(contains("FROM spd_charge_detail_all hvc"), eq(Long.class), eq("%MZ001%"),
                eq("%UID001%"), eq("%UID001%"), eq("%ACME%"), eq("%REG001%"), eq("2026-07-01 00:00:00"),
                eq("2026-07-07 23:59:59"))).thenReturn(1L);
        when(jdbcTemplate.queryForList(argThat(sql -> sql.contains("p.registration_no AS registrationNo")
                        && sql.contains("utc.patient_name_masked")
                        && sql.contains("ORDER BY COALESCE(hvc.charge_time, hvc.create_time) DESC")),
                eq("%MZ001%"), eq("%UID001%"), eq("%UID001%"), eq("%ACME%"), eq("%REG001%"),
                eq("2026-07-01 00:00:00"), eq("2026-07-07 23:59:59"), eq(20), eq(0)))
                .thenReturn(List.of(Map.of(
                        "bizNo", "HV001",
                        "patientNo", "MZ001",
                        "productCode", "P001",
                        "chargeQuantity", BigDecimal.ONE,
                        "unitPrice", BigDecimal.TEN
                )));
        when(jdbcTemplate.queryForList(contains("SUM(hvc.quantity)"),
                eq("%MZ001%"), eq("%UID001%"), eq("%UID001%"), eq("%ACME%"), eq("%REG001%"),
                eq("2026-07-01 00:00:00"), eq("2026-07-07 23:59:59")))
                .thenReturn(List.of(Map.of("totalQuantity", BigDecimal.ONE, "totalAmount", BigDecimal.TEN)));

        Map<String, Object> page = readModel.list("high-value", Map.of(
                "patientNo", "MZ001",
                "uid", "UID001",
                "supplierName", "ACME",
                "registrationNo", "REG001",
                "dateFrom", "2026-07-01",
                "dateTo", "2026-07-07"
        ));

        assertThat(rows(page)).hasSize(1);
        assertThat(page).containsEntry("total", 1L);
        assertThat(summary(page)).containsEntry("totalAmount", BigDecimal.TEN);
    }

    @Test
    @DisplayName("list returns an empty page for unknown closure types")
    void shouldReturnEmptyPageForUnknownType() {
        Map<String, Object> page = readModel.list("unknown", Map.of("page", "1", "size", "20"));

        assertThat(rows(page)).isEmpty();
        assertThat(page).containsEntry("total", 0L);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> summary(Map<String, Object> result) {
        return (Map<String, Object>) result.get("summary");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> events(Map<String, Object> result) {
        return (List<Map<String, Object>>) result.get("events");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> page) {
        return (List<Map<String, Object>>) page.get("rows");
    }
}
