package com.hospital.spd.supplychain;

import java.util.List;

public record StocktakingSheetRequest(
        Long warehouseId,
        Long deptId,
        List<String> scopes,
        boolean includeZeroStock
) {
}
