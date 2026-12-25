package com.hospital.spd.supplychain;

import java.math.BigDecimal;

public record PurchaseOrderItemRequest(
        String productCode,
        @com.hospital.spd.common.WholeQuantity BigDecimal quantity,
        String unit,
        BigDecimal estimatedUnitPrice
) {
    @com.fasterxml.jackson.annotation.JsonIgnore
    @jakarta.validation.constraints.AssertTrue(message = "采购单价须非负，整数最多14位，小数最多6位")
    public boolean isEstimatedUnitPriceValid() {
        if (estimatedUnitPrice == null) return true;
        BigDecimal price = estimatedUnitPrice.stripTrailingZeros();
        return price.signum() >= 0 && price.scale() <= 6 && (long) price.precision() - price.scale() <= 14;
    }
}
