package com.hospital.spd.supplychain;

import java.util.List;

public record PurchaseOrderRequest(
        String supplierName,
        String orderSource,
        String purchaseType,
        String expectedArrivalDate,
        @jakarta.validation.Valid List<PurchaseOrderItemRequest> items,
        Long deptId
) {
    public PurchaseOrderRequest(String supplierName,
                                String orderSource,
                                String expectedArrivalDate,
                                List<PurchaseOrderItemRequest> items) {
        this(supplierName, orderSource, null, expectedArrivalDate, items, null);
    }

    public PurchaseOrderRequest(String supplierName,
                                String orderSource,
                                String expectedArrivalDate,
                                List<PurchaseOrderItemRequest> items,
                                Long deptId) {
        this(supplierName, orderSource, null, expectedArrivalDate, items, deptId);
    }
}
