package com.hospital.spd.supplychain.service;

import com.hospital.spd.common.service.AuditLogService;
import com.hospital.spd.common.service.DocumentKind;
import com.hospital.spd.common.service.DocumentNumberService;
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
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InvoiceServiceTest {

    @Mock private JdbcTemplate jdbcTemplate;
    @Mock private DocumentNumberService documentNumberService;
    @Mock private AuditLogService auditLogService;
    private InvoiceService service;

    @BeforeEach
    void setUp() {
        service = new InvoiceService(jdbcTemplate, documentNumberService, auditLogService);
    }

    @Test
    void creditsAndPendingInvoicesReduceAvailableAmount() {
        when(jdbcTemplate.queryForObject(contains("SELECT total_amount"),eq(BigDecimal.class),eq(9L)))
                .thenReturn(BigDecimal.TEN);
        when(jdbcTemplate.queryForList(contains("supplier_return_credit_line"),eq(BigDecimal.class),eq(9L)))
                .thenReturn(List.of(new BigDecimal("2.50")));
        when(jdbcTemplate.queryForList(contains("department_return_credit_line"),eq(BigDecimal.class),eq(9L)))
                .thenReturn(List.of(BigDecimal.ONE));
        when(jdbcTemplate.queryForList(contains("supplier_invoice"),eq(BigDecimal.class),eq(9L)))
                .thenReturn(List.of(new BigDecimal("5.25")));
        when(jdbcTemplate.queryForList(contains("FROM finance_credit"),eq(BigDecimal.class),eq(9L)))
                .thenReturn(List.of(new BigDecimal("0.25")));
        InvoiceService.requireNetPayable(jdbcTemplate,9L,BigDecimal.ONE);
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                InvoiceService.requireNetPayable(jdbcTemplate,9L,new BigDecimal("1.01")))
                .hasMessageContaining("冲减后应付余额");
    }

    @Test
    void listsInvoicesFromDedicatedInvoiceTable() {
        when(jdbcTemplate.queryForList(contains("FROM supplier_invoice si"), eq(20), eq(0))).thenReturn(List.of(Map.of("invoiceNo", "FP001")));
        when(jdbcTemplate.queryForObject(contains("supplier_invoice"), eq(Long.class))).thenReturn(1L);
        Map<String, Object> page = service.list(Map.of("page", "1", "size", "20"));
        @SuppressWarnings("unchecked") List<Map<String, Object>> rows = (List<Map<String, Object>>) page.get("rows");
        assertThat(rows).containsExactly(Map.of("invoiceNo", "FP001"));
        assertThat(page).containsEntry("total", 1L);
    }

    @Test
    void createsInvoiceWithSharedDocumentNumberAndAudit() {
        when(documentNumberService.next(DocumentKind.SUPPLIER_INVOICE)).thenReturn("FP2026072200001");
        when(jdbcTemplate.queryForObject(contains("FROM supplier"), eq(Long.class), eq(1L))).thenReturn(1L);
        when(jdbcTemplate.queryForObject(contains("FROM supplier_invoice"), eq(Long.class), eq("FP2026072200001"))).thenReturn(9L);
        for (long bill : List.of(11L,12L)) {
            when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.anyString(),eq(BigDecimal.class),eq(bill))).thenReturn(List.of());
            when(jdbcTemplate.queryForList(contains("FROM settlement_bill"),eq(Long.class),eq(bill))).thenReturn(List.of(1L));
            when(jdbcTemplate.queryForObject(contains("SELECT total_amount"),eq(BigDecimal.class),eq(bill))).thenReturn(new BigDecimal("100"));
        }
        when(jdbcTemplate.queryForList(contains("FROM invoice_campus_payable"),eq(1L))).thenReturn(List.of(
                Map.of("settlementId",11L,"campus","东","remaining",new BigDecimal("60")),
                Map.of("settlementId",12L,"campus","西","remaining",new BigDecimal("40"))));
        Map<String, Object> result = service.create(Map.of(
                "supplierId", 1, "invoiceCode", "3100", "invoiceNumber", "000001",
                "supplierConfirmation","RC1","confirmationDate","2026-07-21","groupingMode","combined",
                "allocations",List.of(Map.of("settlementId",11,"campus","东","amount",60),Map.of("settlementId",12,"campus","西","amount",40)),
                "invoiceDate", "2026-07-22", "amount", new BigDecimal("100.00"), "taxAmount", new BigDecimal("13.00")));
        assertThat(result).containsEntry("invoiceNo", "FP2026072200001");
        verify(jdbcTemplate).update(contains("INSERT INTO supplier_invoice"),
                eq("FP2026072200001"), eq(1L), eq("3100"), eq("000001"), eq(java.sql.Date.valueOf("2026-07-22")),
                eq(new BigDecimal("100.00")), eq(new BigDecimal("13.00")), eq(null), eq("pending_verification"), eq(null));
        verify(auditLogService).record("supplier_invoice", "create", 9L, "FP2026072200001", "supplier invoice created");
        org.mockito.Mockito.verify(jdbcTemplate,org.mockito.Mockito.times(2)).update(contains("INSERT INTO invoice_settlement_allocation"),org.mockito.ArgumentMatchers.any(Object[].class));
    }

    @Test
    void rejectsUnacknowledgedRoundingOrDuplicateOccupancyBeforeNumbering() {
        when(jdbcTemplate.queryForObject(contains("FROM supplier"),eq(Long.class),eq(1L))).thenReturn(1L);
        var row = Map.of("settlementId",11,"campus","东","amount","9.997");
        var body = new java.util.HashMap<String,Object>(Map.of(
                "supplierId",1,"invoiceCode","C1","invoiceNumber","N1","amount",10,"invoiceDate","2025-01-10",
                "confirmationDate","2025-01-09","supplierConfirmation","RC","groupingMode","campus",
                "allocations",List.of(row)));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.create(body)).hasMessageContaining("尾差");
        body.put("confirmRounding",true);
        body.put("amount",11);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.create(body)).hasMessageContaining("尾差");
        body.put("allocations",List.of(row,row));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.create(body)).hasMessageContaining("重复结算行");
        org.mockito.Mockito.verifyNoInteractions(documentNumberService,auditLogService);
    }

    @Test
    void separateModeRejectsCrossCampusInvoiceAndMissingConfirmation() {
        when(jdbcTemplate.queryForObject(contains("FROM supplier"),eq(Long.class),eq(1L))).thenReturn(1L);
        var body = new java.util.HashMap<String,Object>(Map.of(
                "supplierId",1,"invoiceCode","C1","invoiceNumber","N1","amount",10,"invoiceDate","2025-01-10",
                "confirmationDate","2025-01-09","groupingMode","campus",
                "allocations",List.of(Map.of("settlementId",11,"campus","东","amount",6),Map.of("settlementId",12,"campus","西","amount",4))));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.create(body)).hasMessageContaining("supplierConfirmation");
        body.put("supplierConfirmation","RC");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.create(body)).hasMessageContaining("同一院区");
        body.put("confirmationDate","2025-01-11");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.create(body)).hasMessageContaining("先确认");
        org.mockito.Mockito.verifyNoInteractions(documentNumberService,auditLogService);
    }
    @Test
    void refusesAnotherSuppliersSettlementBeforeCreatingInvoice() {
        when(jdbcTemplate.queryForObject(contains("FROM supplier"), eq(Long.class), eq(1L))).thenReturn(1L);
        when(jdbcTemplate.queryForList(contains("FROM settlement_bill"), eq(Long.class), eq(99L))).thenReturn(List.of(2L));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.create(Map.of(
                "supplierId", 1, "invoiceCode", "C1", "invoiceNumber", "N1", "invoiceDate", "2026-10-28",
                "amount", BigDecimal.TEN, "settlementId", 99)))
                .hasMessageContaining("同一供应商");
        org.mockito.Mockito.verifyNoInteractions(documentNumberService, auditLogService);
    }
}
