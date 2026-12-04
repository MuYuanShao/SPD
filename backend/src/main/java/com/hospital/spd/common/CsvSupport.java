package com.hospital.spd.common;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Parses the CSV files exchanged by master-data import/export without treating
 * commas or quotes inside a cell as delimiters.
 */
public final class CsvSupport {
    private CsvSupport() {
    }

    public static List<String> parseLine(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        String source = line == null ? "" : line;
        for (int index = 0; index < source.length(); index++) {
            char character = source.charAt(index);
            char next = index + 1 < source.length() ? source.charAt(index + 1) : '\0';
            if (character == '"' && quoted && next == '"') {
                current.append('"');
                index++;
            } else if (character == '"') {
                quoted = !quoted;
            } else if (character == ',' && !quoted) {
                cells.add(current.toString().replace("\uFEFF", "").trim());
                current.setLength(0);
            } else {
                current.append(character);
            }
        }
        cells.add(current.toString().replace("\uFEFF", "").trim());
        return cells;
    }

    /** Returns normalized header name to zero-based column index. */
    public static Map<String, Integer> headerIndexes(String headerLine) {
        List<String> headers = parseLine(headerLine);
        Map<String, Integer> indexes = new LinkedHashMap<>();
        for (int index = 0; index < headers.size(); index++) {
            String key = normalizeHeader(headers.get(index));
            if (!key.isEmpty() && !indexes.containsKey(key)) {
                indexes.put(key, index);
            }
        }
        return indexes;
    }

    public static int column(Map<String, Integer> headers, String... aliases) {
        for (String alias : aliases) {
            Integer index = headers.get(normalizeHeader(alias));
            if (index != null) {
                return index;
            }
        }
        return -1;
    }

    public static String value(List<String> cells, Map<String, Integer> headers, String... aliases) {
        int index = column(headers, aliases);
        if (index < 0 || index >= cells.size()) {
            return "";
        }
        return cells.get(index) == null ? "" : cells.get(index).trim();
    }

    private static String normalizeHeader(String value) {
        return value == null ? "" : value.replace("\uFEFF", "").trim().toLowerCase(Locale.ROOT)
                .replace(" ", "").replace("_", "");
    }
}
