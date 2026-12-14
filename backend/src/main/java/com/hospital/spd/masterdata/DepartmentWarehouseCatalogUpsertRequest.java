package com.hospital.spd.masterdata;

public record DepartmentWarehouseCatalogUpsertRequest(
        String deptName,
        String warehouseName,
        String productCode,
        Integer status,
        String deptCode
) {
    public DepartmentWarehouseCatalogUpsertRequest(String deptName, String warehouseName, String productCode, Integer status) {
        this(deptName, warehouseName, productCode, status, null);
    }
}
