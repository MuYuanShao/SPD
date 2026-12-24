package com.hospital.spd.supplychain;

import java.math.BigDecimal;

/** Client snapshot prevents a repeated partial conversion from consuming another tranche. */
public record PurchaseDemandConversion(long demandId, long warehouseId, long supplierId,
                                       BigDecimal quantity, BigDecimal expectedConvertedQty) {}
