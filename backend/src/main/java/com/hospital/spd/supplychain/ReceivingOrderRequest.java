package com.hospital.spd.supplychain;

import java.util.List;

public record ReceivingOrderRequest(
        String sourceType,
        String purchaseOrderNo,
        Long supplierId,
        String supplierName,
        String warehouseCode,
        String warehouseName,
        String receivingType,
        Boolean isAgent,
        String remark,
        @jakarta.validation.Valid List<ReceivingItemRequest> items,
        Boolean initialStock,
        String deliveryNoteNo,
        String originalNoteNo,
        java.math.BigDecimal originalNoteAmount,
        java.math.BigDecimal shipmentAmount
) {
    public ReceivingOrderRequest(String sourceType, String purchaseOrderNo, Long supplierId, String supplierName,
                                 String warehouseCode, String warehouseName, String receivingType, Boolean isAgent,
                                 String remark, List<ReceivingItemRequest> items, Boolean initialStock) {
        this(sourceType, purchaseOrderNo, supplierId, supplierName, warehouseCode, warehouseName,
                receivingType, isAgent, remark, items, initialStock, null, null, null, null);
    }

    public ReceivingOrderRequest(String sourceType, String purchaseOrderNo, Long supplierId, String supplierName,
                                 String warehouseCode, String warehouseName, String receivingType, Boolean isAgent,
                                 String remark, List<ReceivingItemRequest> items) {
        this(sourceType, purchaseOrderNo, supplierId, supplierName, warehouseCode, warehouseName,
                receivingType, isAgent, remark, items, null);
    }

    public ReceivingOrderRequest(String purchaseOrderNo, String supplierName, String warehouseName,
                                 String receivingType, Boolean isAgent, String remark,
                                 @jakarta.validation.Valid List<ReceivingItemRequest> items) {
        this(null, purchaseOrderNo, null, supplierName, null, warehouseName,
                receivingType, isAgent, remark, items);
    }
}
