package com.hospital.spd.supplychain.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.support.KeyHolder;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class QuotaPackagePricingServiceTest {
    @Mock JdbcTemplate jdbc;
    QuotaPackagePricingService service;

    @BeforeEach
    void setup() { service = new QuotaPackagePricingService(jdbc); }

    Map<String, Object> before() {
        return Map.of("productId", 1L, "unitPrice", new BigDecimal("2"), "unit", "支");
    }

    @Test
    void returnedPackageWithReleasedBillRefreshesNonNullOldPriceAndRecordsDifference() {
        mockReturnedPackage();
        var refresh = service.refreshAfterConsumptionReversal(55L).orElseThrow();
        assertThat(refresh.oldAmount()).isEqualByComparingTo("25");
        assertThat(refresh.newAmount()).isEqualByComparingTo("37.5");
        assertThat(refresh.differenceAmount()).isEqualByComparingTo("12.5");
        verify(jdbc).update(contains("SET settlement_unit_price = ?"), eq(new BigDecimal("3.75")), eq(1L), eq(55L));
        verify(jdbc, never()).update(contains("quota_package_label_source"), any(Object[].class));
    }

    @Test
    void returnedPackageKeepsPriceWhenAnotherSourceStillHasSettlement() {
        mockReturnedPackage();
        when(jdbc.queryForList(contains("JOIN quota_package_label label ON label.trace_code_id"), eq(Long.class), eq(55L)))
                .thenReturn(List.of(99L));
        assertThat(service.refreshAfterConsumptionReversal(55L)).isEmpty();
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    private void mockReturnedPackage() {
        when(jdbc.queryForObject(contains("SELECT product_id FROM quota_package_label"), eq(Long.class), eq(55L)))
                .thenReturn(1L);
        when(jdbc.queryForMap(contains("FROM product WHERE product_id"), eq(1L)))
                .thenReturn(Map.of("unitPrice", new BigDecimal("3.75"), "priceVersion", 1L));
        when(jdbc.queryForMap(contains("FROM quota_package_label WHERE label_id"), eq(55L)))
                .thenReturn(Map.of("status", "signed", "quantity", BigDecimal.TEN,
                        "unitPrice", new BigDecimal("2.5"), "priceVersion", 0L));
        when(jdbc.queryForList(contains("SELECT source_id FROM quota_package_label_source"), eq(Long.class), eq(55L)))
                .thenReturn(List.of(77L));
    }

    @Test
    void unchangedPriceDoesNotCreateAdjustment() {
        when(jdbc.queryForMap(contains("FROM product WHERE product_id"), eq(1L)))
                .thenReturn(Map.of("unitPrice", new BigDecimal("2.0000"), "unit", "支"));
        service.afterCatalogApproval("APP1", before(), 1);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verify(jdbc, never()).update(any(PreparedStatementCreator.class), any(KeyHolder.class));
    }

    @Test
    void admissionWithoutPreviousCatalogDoesNotReprice() {
        service.afterCatalogApproval("NEW", null, 1);
        verifyNoInteractions(jdbc);
    }

    @Test
    void unitChangeAbortsCombinedPriceAdjustment() {
        when(jdbc.queryForMap(contains("FROM product WHERE product_id"), eq(1L)))
                .thenReturn(Map.of("unitPrice", new BigDecimal("3"), "unit", "盒"));
        assertThatThrownBy(() -> service.afterCatalogApproval("APP1", before(), 1))
                .hasMessageContaining("不能同时变更基本单位");
    }

    @Test
    void repeatedApprovalDoesNotIncrementVersion() {
        when(jdbc.queryForMap(contains("FROM product WHERE product_id"), eq(1L)))
                .thenReturn(Map.of("unitPrice", new BigDecimal("3"), "unit", "支"));
        when(jdbc.queryForList(contains("SELECT change_id"), eq(Long.class), eq("APP1"))).thenReturn(List.of(9L));
        service.afterCatalogApproval("APP1", before(), 1);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void sourceWithoutSettlementStillRequiresSourceIdentity() {
        assertThat(service.isSettlementLocked(1)).isTrue();
        verify(jdbc, never()).queryForList(contains("FROM settlement_bill_item"), eq(Long.class), any(), any(), any());
    }

    private Map<String,Object> source(long batch, long supplier, String price) {
        return Map.of("productId",1L,"traceCodeId",10L,"sourceBizId",batch,"itemId",batch,
                "batchId",batch,"supplierId",supplier,"quantity",BigDecimal.ONE,"unitPrice",new BigDecimal(price));
    }

    private void packageRows(List<Map<String,Object>> rows) {
        when(jdbc.queryForList(contains("WHERE trace_code_id = ?"),eq(10L)))
                .thenReturn(List.of(Map.of("labelId",1L,"unitPrice",new BigDecimal("2.5"))));
        when(jdbc.queryForList(contains("FROM quota_package_label_source src"),eq(1L))).thenReturn(List.of(
                Map.of("batchId",41L,"quantity",BigDecimal.ONE,"packageQuantity",new BigDecimal("2")),
                Map.of("batchId",42L,"quantity",BigDecimal.ONE,"packageQuantity",new BigDecimal("2"))));
        when(jdbc.queryForList(contains("FROM department_consumption_item origin"),eq(1L),eq(41L))).thenReturn(rows);
    }

    @Test void differentSuppliersKeepTheirOwnAmounts() {
        var rows = List.of(source(41,1,"2"),source(42,2,"3"));
        packageRows(rows);
        var priced = service.settlementRows(SettlementPointService.DEPARTMENT_CONSUMPTION,rows);
        assertThat(priced).extracting(r->r.get("amount")).containsExactly(new BigDecimal("2.0000"),new BigDecimal("3.0000"));
        assertThat(rows.get(0)).doesNotContainKey("amount");
    }

    @Test void sameSupplierAndZeroPriceRemainIndependent() {
        var rows = List.of(source(41,1,"0"),source(42,1,"3"));
        packageRows(rows);
        var priced = service.settlementRows(SettlementPointService.DEPARTMENT_CONSUMPTION,rows);
        assertThat(priced).extracting(r->r.get("amount")).containsExactly(new BigDecimal("0.0000"),new BigDecimal("3.0000"));
    }

    @Test void supplierCatchupCannotRedistributeEarlierBills() {
        var first = source(41,1,"2");
        packageRows(List.of(first,source(42,2,"3")));
        var priced = service.settlementRows(SettlementPointService.DEPARTMENT_CONSUMPTION,List.of(first));
        assertThat(priced).singleElement().satisfies(row->assertThat(row.get("amount")).isEqualTo(new BigDecimal("2.0000")));
    }

    @Test void sameTotalFromWrongBatchesRejected() {
        var rows = List.of(source(41,1,"2"),source(43,2,"3"));
        packageRows(rows);
        assertThatThrownBy(()->service.settlementRows(SettlementPointService.DEPARTMENT_CONSUMPTION,rows))
                .hasMessageContaining("来源批次");
    }
}
