package com.hospital.spd.system.service;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;

final class InsuranceWorkbook {
    static final List<String> HEADERS = List.of("15位医用耗材分类代码", "三级分类代码", "一级医保分类", "二级医保分类", "三级医保分类", "医保通用名代码", "医保通用名", "材质代码", "耗材材质", "规格代码", "规格特征参数");
    record Entry(List<String> values, boolean enabled) {}
    record Parsed(Map<String, Entry> entries, int duplicates, Set<String> conflicts, boolean referenceOnly) {}

    static String hash(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static Parsed parse(byte[] bytes, LocalDate date) {
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Sheet sheet = book.getSheetAt(0);
            DataFormatter fmt = new DataFormatter(Locale.ROOT);
            Row head = sheet.getRow(0);
            if (head == null || head.getLastCellNum() < 11 || head.getLastCellNum() > 12)
                throw new IllegalArgumentException("首张表需要11个标准列，可附加状态列");
            for (int j = 0; j < head.getLastCellNum(); j++) {
                String expected = j == 11 ? "状态" : HEADERS.get(j);
                if (!expected.equals(fmt.formatCellValue(head.getCell(j)).strip()))
                    throw new IllegalArgumentException("首张表第" + (j+1) + "列应为" + expected);
            }
            Map<String,Entry> entries = new TreeMap<>();
            Set<String> conflicts = new HashSet<>();
            Map<String,String> paths = new HashMap<>();
            int duplicates = 0;
            for (Row row : sheet) {
                if (row.getRowNum() == 0) continue;
                String line = "第" + (row.getRowNum()+1) + "行";
                if (row.getLastCellNum() > head.getLastCellNum()) throw new IllegalArgumentException(line + "存在未定义列");
                List<String> values = new ArrayList<>();
                for (int j = 0; j < head.getLastCellNum(); j++) {
                    Cell cell = row.getCell(j);
                    if (cell != null && (cell.getCellType() == CellType.FORMULA || cell.getCellType() == CellType.ERROR))
                        throw new IllegalArgumentException(line + "不支持公式或错误单元格");
                    values.add(fmt.formatCellValue(cell).strip());
                }
                if (values.stream().allMatch(String::isEmpty)) continue;
                String status = values.size() == 12 ? values.remove(11) : "启用";
                if (!Set.of("启用","停用").contains(status)) throw new IllegalArgumentException(line + "状态应为启用或停用");
                for (int j = 0; j < values.size(); j++) {
                    if (values.get(j).isBlank() || values.get(j).length() > (j == 10 ? 500 : 120))
                        throw new IllegalArgumentException(line + HEADERS.get(j) + "缺失或过长");
                }
                String code = values.get(0);
                if (!code.matches("C[0-9]{14}") || !values.get(1).equals(code.substring(0,7))
                        || !values.get(5).equals(code.substring(7,10)) || !values.get(7).equals(code.substring(10,12))
                        || !values.get(9).equals(code.substring(12)))
                    throw new IllegalArgumentException(line + "分类码或分段不一致，请保留前导零");
                Entry entry = new Entry(List.copyOf(values), "启用".equals(status));
                Entry prior = entries.putIfAbsent(code, entry);
                if (prior != null) {
                    if (prior.equals(entry)) duplicates++;
                    else conflicts.add(code);
                }
                int[] levels = {3,5,7,10,12};
                int[] names = {2,3,4,6,8};
                for (int j = 0; j < levels.length; j++) {
                    String name = values.get(names[j]);
                    String old = paths.putIfAbsent(code.substring(0, levels[j]), name);
                    if (old != null && !old.equals(name)) conflicts.add(code);
                }
            }
            if (entries.isEmpty()) throw new IllegalArgumentException("字典没有可导入的明细");
            String fingerprint = hash(String.join("", entries.keySet()).getBytes(StandardCharsets.UTF_8));
            boolean reference = !date.isAfter(LocalDate.of(2022,5,18))
                    || fingerprint.equals("bf80324a6df4650481451288f9f89c7a7573251d213388500c0e2acbe1ff5e59");
            return new Parsed(entries, duplicates, conflicts, reference);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("无法读取字典，请使用标准 xlsx 工作簿", ex);
        }
    }
}
