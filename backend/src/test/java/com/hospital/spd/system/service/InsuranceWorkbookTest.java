package com.hospital.spd.system.service;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class InsuranceWorkbookTest {
    static final LocalDate DATE = LocalDate.of(2025,1,1);
    static String[] sample(String last, String name) {
        return new String[]{"C01010100101"+last,"C010101","测试一级","测试二级","测试三级","001","测试通用名","01","测试材质",last,name};
    }
    static byte[] workbook(String[]... data) throws java.io.IOException {
        try (var book = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            var sheet = book.createSheet();
            var header = sheet.createRow(0);
            int col = 0;
            for (String title : InsuranceWorkbook.HEADERS) header.createCell(col++).setCellValue(title);
            if (data[0].length == 12) header.createCell(11).setCellValue("状态");
            for (int i=0; i<data.length; i++) {
                var row = sheet.createRow(i+1);
                for (int j=0;j<data[i].length;j++) row.createCell(j).setCellValue(data[i][j]);
            }
            book.write(out);
            return out.toByteArray();
        }
    }

    @Test void duplicateAndConflictAreDifferent() throws Exception {
        var a = sample("001","甲");
        var parsed = InsuranceWorkbook.parse(workbook(a,a,sample("001","乙")),DATE);
        assertThat(parsed.duplicates()).isEqualTo(1);
        assertThat(parsed.conflicts()).containsExactly(a[0]);
        assertThat(parsed.entries().get(a[0]).values().get(7)).isEqualTo("01");
    }

    @Test void rejectsMissingZeroAndIncompleteRecord() {
        var row = sample("001","甲");
        row[5] = "1";
        assertThatThrownBy(() -> InsuranceWorkbook.parse(workbook(row),DATE)).hasMessageContaining("分段");
        row[5] = "001";
        row[8] = "";
        assertThatThrownBy(() -> InsuranceWorkbook.parse(workbook(row),DATE)).hasMessageContaining("缺失");
    }

    @Test void verifiesBatchAndAllColumns() {
        var jdbc = mock(JdbcTemplate.class);
        var row = sample("001","甲");
        Map<String,Object> entry = new HashMap<>();
        Map<String,String> snapshot = new HashMap<>();
        for (int i=0;i<row.length;i++) {
            entry.put(InsuranceDictionaryService.KEYS.get(i),row[i]);
            snapshot.put(InsuranceDictionaryService.KEYS.get(i),row[i]);
        }
        when(jdbc.queryForObject(contains("FOR SHARE"),eq(Long.class))).thenReturn(2L);
        when(jdbc.queryForList(contains("enabled=1"),eq(2L),eq(row[0]))).thenReturn(List.of(entry));
        snapshot.put("insuranceBatch","2");
        InsuranceDictionaryService.validate(jdbc,snapshot);
        snapshot.put("medicalInsuranceCode",row[0]+"000123");
        InsuranceDictionaryService.validate(jdbc,snapshot);
        snapshot.put("medicalInsuranceCode","C01010100101002"+"000123");
        assertThatThrownBy(() -> InsuranceDictionaryService.validate(jdbc,snapshot)).hasMessageContaining("不一致");
        snapshot.remove("medicalInsuranceCode");
        snapshot.put("insuranceMaterial","伪造");
        assertThatThrownBy(() -> InsuranceDictionaryService.validate(jdbc,snapshot)).hasMessageContaining("组合");
        snapshot.put("insuranceBatch","1");
        assertThatThrownBy(() -> InsuranceDictionaryService.validate(jdbc,snapshot)).hasMessageContaining("失效");
    }

    @Test void medicalCodeRejectsShortMissingAndDisabledPrefixes() {
        var db = mock(JdbcTemplate.class);
        var fields = new HashMap<String,String>();
        fields.put("medicalInsuranceCode","C123");
        assertThatThrownBy(() -> InsuranceDictionaryService.fillFromMedicalCode(db,fields)).hasMessageContaining("15");
        fields.put("medicalInsuranceCode","C0101010010100112345");
        when(db.queryForObject(contains("FOR SHARE"),eq(Long.class))).thenReturn(0L,1L);
        assertThatThrownBy(() -> InsuranceDictionaryService.fillFromMedicalCode(db,fields)).hasMessageContaining("暂无生效");
        assertThatThrownBy(() -> InsuranceDictionaryService.fillFromMedicalCode(db,fields)).hasMessageContaining("未匹配");
    }

    @Test @EnabledIfEnvironmentVariable(named="SPD_INSURANCE_SAMPLE",matches=".+")
    void referenceWorkbookIsNotPublishable() throws Exception {
        var result = InsuranceWorkbook.parse(Files.readAllBytes(Path.of(System.getenv("SPD_INSURANCE_SAMPLE"))),DATE);
        assertThat(result.entries()).hasSize(5086);
        assertThat(result.conflicts()).isEmpty();
        assertThat(result.referenceOnly()).isTrue();
    }
}
