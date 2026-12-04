package com.hospital.spd.common;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CsvSupportTest {
    @Test
    void parsesQuotedCellsAndCommas() {
        List<String> cells = CsvSupport.parseLine("\"SUP-1\",\"供应商,一\",\"913100000000000000\"");
        assertThat(cells).containsExactly("SUP-1", "供应商,一", "913100000000000000");
    }

    @Test
    void mapsChineseAndEnglishHeaders() {
        Map<String, Integer> headers = CsvSupport.headerIndexes(
                "\uFEFF供应商编码,供应商名称,统一社会信用代码,类型,联系人,联系电话");
        assertThat(CsvSupport.value(List.of("S1", "名称", "913100000000000000", "配送商", "张三", "138"), headers,
                "code", "supplierCode", "供应商编码")).isEqualTo("S1");
        assertThat(CsvSupport.value(List.of("S1", "名称", "913100000000000000", "配送商", "张三", "138"), headers,
                "creditCode", "统一社会信用代码")).isEqualTo("913100000000000000");
    }

    @Test
    void readsLegacyEnglishHeaders() {
        Map<String, Integer> headers = CsvSupport.headerIndexes("code,name,creditCode,type,contactName,contactPhone");
        assertThat(CsvSupport.value(List.of("S1", "名称", "913100000000000000", "配送商", "张三", "138"), headers,
                "name", "supplierName", "供应商名称")).isEqualTo("名称");
    }
}
