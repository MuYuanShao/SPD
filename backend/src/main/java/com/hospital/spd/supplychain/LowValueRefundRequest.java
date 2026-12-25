package com.hospital.spd.supplychain;

import java.math.BigDecimal;
import java.util.List;

public record LowValueRefundRequest(String externalChargeNo, String consumptionNo, String refundNo, List<Line> items) {
    public record Line(Long itemId, BigDecimal quantity) {}
}
