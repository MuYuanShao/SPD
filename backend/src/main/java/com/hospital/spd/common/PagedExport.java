package com.hospital.spd.common;

import com.hospital.spd.masterdata.MasterDataPage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Reads every page of a master-data query so an export is not silently limited
 * to the page the operator happened to be viewing.
 */
public final class PagedExport {
    private PagedExport() {
    }

    public static List<Map<String, Object>> collect(
            Function<Map<String, String>, MasterDataPage> reader,
            Map<String, String> params
    ) {
        List<Map<String, Object>> all = new ArrayList<>();
        Map<String, String> query = new HashMap<>(params == null ? Map.of() : params);
        int page = 1;
        while (true) {
            query.put("page", String.valueOf(page));
            query.put("size", String.valueOf(PageRequest.MAX_SIZE));
            MasterDataPage result = reader.apply(query);
            List<Map<String, Object>> rows = result.rows() == null ? List.of() : result.rows();
            all.addAll(rows);
            if (rows.size() < PageRequest.MAX_SIZE || all.size() >= result.total()) {
                break;
            }
            page++;
        }
        return all;
    }
}
