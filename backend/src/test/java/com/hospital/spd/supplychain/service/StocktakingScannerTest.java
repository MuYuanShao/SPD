package com.hospital.spd.supplychain.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class StocktakingScannerTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final StocktakingScanner scanner = new StocktakingScanner(db);

    private void match(String type, String code, int qty) {
        when(db.queryForList(contains("scan_mode = '" + type + "'"), eq(7L), eq(code), eq(code), eq(code)))
                .thenReturn(List.of(Map.of("itemId", 1L, "traceId", 5L, "qty", BigDecimal.valueOf(qty))));
    }

    @Test void packageCountsContents() {
        match("quota", "PK", 8);
        when(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class)).thenReturn(23L);
        when(db.queryForObject(contains("SUM(quantity)"), eq(BigDecimal.class), eq(1L))).thenReturn(BigDecimal.TEN);
        assertThat(scanner.scan(7L, "PK", 2L)).containsEntry("actualQty", BigDecimal.TEN).containsEntry("scanId", 23L);
        verify(db).update(contains("INSERT INTO inventory_stocktaking_scan"), eq(7L), eq(1L), eq(5L), eq("PK"), eq(BigDecimal.valueOf(8)), eq(2L));
    }

    @Test void rejectsAmbiguousMissingAndDuplicateIdentities() {
        assertThatThrownBy(() -> scanner.scan(7L, "X", 2L)).hasMessageContaining("未匹配");
        match("high", "UDI", 1);
        match("quota", "UDI", 8);
        assertThatThrownBy(() -> scanner.scan(7L, "UDI", 2L)).hasMessageContaining("多个实例");
        match("high", "UID", 1);
        when(db.queryForList(contains("SELECT scan_id"), eq(7L), eq(5L))).thenReturn(List.of(Map.of("scan_id", 1L)));
        assertThatThrownBy(() -> scanner.scan(7L, "UID", 2L)).hasMessageContaining("未重复");
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test void equalQuantityWithDifferentIdentityCannotPass() {
        when(db.queryForList(contains("scan_mode = 'high'"), eq(7L), eq(1L)))
                .thenReturn(List.of(Map.of("traceId", 5L, "qty", BigDecimal.ONE)));
        when(db.queryForList(contains("SELECT trace_code_id"), eq(1L)))
                .thenReturn(List.of(Map.of("traceId", 6L, "qty", BigDecimal.ONE)));
        assertThatThrownBy(() -> scanner.verify(7L, Map.of("itemId", 1L, "scanMode", "high",
                "actualQty", BigDecimal.ONE, "diffQty", BigDecimal.ZERO))).hasMessageContaining("不一致");
    }
}
