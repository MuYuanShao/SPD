package com.hospital.spd.supplychain;

import java.util.List;

public record StocktakingSheetRequest(
        Long warehouseId,
        Long deptId,
        List<String> scopes,
        boolean includeZeroStock,
        String requestKey,
        boolean blind
) {
    public StocktakingSheetRequest(Long warehouseId, Long deptId, List<String> scopes, boolean includeZeroStock, String requestKey) {
        this(warehouseId, deptId, scopes, includeZeroStock, requestKey, false);
    }
    public StocktakingSheetRequest(Long warehouseId, Long deptId, List<String> scopes, boolean includeZeroStock) {
        this(warehouseId, deptId, scopes, includeZeroStock, null);
    }
}
