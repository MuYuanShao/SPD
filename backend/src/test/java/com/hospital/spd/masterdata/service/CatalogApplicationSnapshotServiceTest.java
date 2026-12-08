package com.hospital.spd.masterdata.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CatalogApplicationSnapshotServiceTest {
    @Mock JdbcTemplate jdbc;

    @Test
    void disabledProductInformationChangeKeepsStatusAndWritesImmutablePriceDiff() throws Exception {
        Map<String, Object> pending = new HashMap<>();
        pending.put("product_code", "P001");
        pending.put("product_name", "耗材");
        pending.put("spec_model", "10ml");
        pending.put("unit", "支");
        pending.put("purchase_price", new BigDecimal("2.00"));
        Map<String, Object> current = new HashMap<>(pending);
        current.put("product_id", 8L);
        current.put("purchase_price", new BigDecimal("1.50"));
        current.put("status", 0);
        when(jdbc.queryForMap(anyString(), eq(9L))).thenReturn(pending);
        when(jdbc.queryForList(anyString(), eq("P001"))).thenReturn(List.of(current));

        new CatalogApplicationSnapshotService(jdbc, new ObjectMapper())
                .write(9L, "信息变更", "调整采购信息", null);

        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(anyString(), args.capture());
        JsonNode snapshot = new ObjectMapper().readTree(String.valueOf(args.getValue()[0]));
        JsonNode diff = new ObjectMapper().readTree(String.valueOf(args.getValue()[1]));
        assertThat(snapshot.path("status").asInt()).isZero();
        assertThat(snapshot.path("targetStatus").asInt()).isZero();
        assertThat(diff.path("items").toString()).contains("采购价", "1.50", "2.00");
    }

    @Test
    void disableApplicationRecordsExplicitStatusChange() throws Exception {
        Map<String, Object> pending = new HashMap<>();
        pending.put("product_code", "P002");
        Map<String, Object> current = new HashMap<>(pending);
        current.put("product_id", 10L);
        current.put("status", 1);
        when(jdbc.queryForMap(anyString(), eq(11L))).thenReturn(pending);
        when(jdbc.queryForList(anyString(), eq("P002"))).thenReturn(List.of(current));

        new CatalogApplicationSnapshotService(jdbc, new ObjectMapper())
                .write(11L, "停用申请", "停止使用", null);

        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(anyString(), args.capture());
        JsonNode diff = new ObjectMapper().readTree(String.valueOf(args.getValue()[1]));
        assertThat(diff.path("items").toString()).contains("启停状态", "启用", "停用");
    }
    @Test
    void editsCompareAgainstSubmittedValuesAndListSummarizesTheSameItems() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        String snapshot = """
                {"productCode":"P1","targetStatus":1,"before":{"status":1,"supplier_id":1,
                "supplier_name":"供应商甲","purchase_price":10.00,"storage_condition":"常温"}}
                """;
        when(jdbc.queryForMap(anyString(), eq(7L))).thenReturn(Map.of(
                "product_code", "P1", "product_snapshot", snapshot, "supplier_id", 2,
                "supplier_name", "供应商乙", "purchase_price", new BigDecimal("10.0000")));
        new CatalogApplicationSnapshotService(jdbc, mapper).updateAfterEdit(7L, "信息变更", null, null);
        var diff = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(anyString(), anyString(), diff.capture(), eq(7L));
        verify(jdbc, never()).queryForList(contains("FROM product p"), anyString());
        var row = mock(ResultSet.class);
        when(row.getString("change_diff")).thenReturn(diff.getValue());
        when(row.getString("application_type")).thenReturn("信息变更");
        var reader = new ProductApprovalChangeItems(jdbc);
        var changes = reader.load(row);
        assertThat(changes).hasSize(2);
        assertThat(changes.get(0).beforeValue()).isEqualTo("供应商甲");
        assertThat(changes.get(0).afterValue()).isEqualTo("供应商乙");
        assertThat(changes.get(1).afterValue()).isEqualTo("（空）");
        assertThat(reader.summary(row)).isEqualTo("供应商、储存条件，共 2 项变更");
    }

    @Test
    void resubmittedPriceChangeKeepsNewRoundsDisabledStatus() throws Exception {
        when(jdbc.queryForMap(anyString(), eq(12L))).thenReturn(Map.of("product_code", "P2",
                "product_snapshot", "{\"targetStatus\":1}", "purchase_price", BigDecimal.TEN));
        when(jdbc.queryForList(anyString(), eq("P2"))).thenReturn(List.of(Map.of(
                "product_code", "P2", "status", 0, "purchase_price", BigDecimal.ONE)));
        var mapper = new ObjectMapper();
        new CatalogApplicationSnapshotService(jdbc, mapper).write(12L, "价格调整", null, null);
        var args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(anyString(), args.capture());
        assertThat(mapper.readTree(args.getValue()[0].toString()).path("targetStatus").asInt()).isZero();
    }

    @Test
    void priceApplicationRejectsSupplierEdits() {
        var mapper = new ObjectMapper();
        var data = new HashMap<String, Object>();
        data.put("applicationType", "价格调整");
        data.put("supplierName", "供应商甲");
        var original = mapper.convertValue(data, com.hospital.spd.masterdata.PendingProductApplicationDetail.class);
        for (String flag : List.of("volumeBased", "centralizedProcurement", "domestic", "chargeable",
                "highValue", "coldChain", "quotaManaged", "keyMonitored")) data.put(flag, false);
        data.put("purchasePrice", BigDecimal.TEN);
        var service = new CatalogApplicationSnapshotService(jdbc, mapper);
        service.validateEdit(original, mapper.convertValue(data,
                com.hospital.spd.masterdata.PendingProductApplicationRequest.class), "价格调整");
        data.put("supplierName", "供应商乙");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.validateEdit(original,
                mapper.convertValue(data, com.hospital.spd.masterdata.PendingProductApplicationRequest.class), "价格调整"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void legacyPriceSummaryReadsJoinedBaselineWithoutAdditionalQueries() throws Exception {
        var row = mock(ResultSet.class);
        when(row.getString("application_type")).thenReturn("价格调整");
        when(row.getObject("original_product_id")).thenReturn(8L);
        when(row.getObject("original_purchase_price")).thenReturn(BigDecimal.ONE);
        when(row.getObject("purchase_price")).thenReturn(BigDecimal.TEN);
        assertThat(new ProductApprovalChangeItems(jdbc).summary(row)).isEqualTo("采购价，共 1 项变更");
        org.mockito.Mockito.verifyNoInteractions(jdbc);
    }
}
