package com.hospital.spd.supplychain;

import java.util.List;

public record StocktakingSheetRequest(
        Long warehouseId,
        Long deptId,
        List<String> scopes,
        boolean includeZeroStock,
        String requestKey
) {
    public StocktakingSheetRequest(Long warehouseId, Long deptId, List<String> scopes, boolean includeZeroStock) {
        this(warehouseId, deptId, scopes, includeZeroStock, null);
    }
}
