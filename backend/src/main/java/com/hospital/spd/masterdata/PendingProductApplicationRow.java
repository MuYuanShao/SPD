package com.hospital.spd.masterdata;

import java.math.BigDecimal;

public record PendingProductApplicationRow(
        String no,
        String type,
        String product,
        String supplier,
        String applicant,
        String time,
        String status,
        String statusTone,
        boolean warning,
        String productCode,
        String changeSummary,
        String manufacturerName,
        String registrationNo,
        String contractCode,
        String firstCategory,
        String secondCategory,
        String thirdCategory,
        Boolean volumeBased,
        Boolean centralizedProcurement,
        Boolean domestic,
        Boolean chargeable,
        BigDecimal purchasePrice,
        String purchaseUnit,
        String udiCode,
        Boolean quotaManaged,
        Boolean keyMonitored,
        String createTime,
        String updateTime,
        String specModel,
        String genericName,
        String aliasName,
        java.util.Map<String, String> additionalFields
) {
    public PendingProductApplicationRow(
        String no,
        String type,
        String product,
        String supplier,
        String applicant,
        String time,
        String status,
        String statusTone,
        boolean warning,
        String productCode,
        String changeSummary,
        String manufacturerName,
        String registrationNo,
        String contractCode,
        String firstCategory,
        String secondCategory,
        String thirdCategory,
        Boolean volumeBased,
        Boolean centralizedProcurement,
        Boolean domestic,
        Boolean chargeable,
        BigDecimal purchasePrice,
        String purchaseUnit,
        String udiCode,
        Boolean quotaManaged,
        Boolean keyMonitored,
        String createTime,
        String updateTime,
        String specModel,
        String genericName,
        String aliasName
    ) {
        this(no, type, product, supplier, applicant, time,
                status, statusTone, warning, productCode, changeSummary, manufacturerName,
                registrationNo, contractCode, firstCategory, secondCategory, thirdCategory, volumeBased,
                centralizedProcurement, domestic, chargeable, purchasePrice, purchaseUnit, udiCode,
                quotaManaged, keyMonitored, createTime, updateTime, specModel, genericName,
                aliasName, null);
    }

    public PendingProductApplicationRow(
        String no,
        String type,
        String product,
        String supplier,
        String applicant,
        String time,
        String status,
        String statusTone,
        boolean warning,
        String productCode,
        String changeSummary,
        String manufacturerName,
        String registrationNo,
        String contractCode,
        String firstCategory,
        String secondCategory,
        String thirdCategory,
        Boolean volumeBased,
        Boolean centralizedProcurement,
        Boolean domestic,
        Boolean chargeable,
        BigDecimal purchasePrice,
        String purchaseUnit,
        String udiCode,
        Boolean quotaManaged,
        Boolean keyMonitored,
        String createTime,
        String updateTime,
        String specModel
    ) {
        this(no, type, product, supplier, applicant, time, status,
                statusTone, warning, productCode, changeSummary, manufacturerName, registrationNo, contractCode,
                firstCategory, secondCategory, thirdCategory, volumeBased, centralizedProcurement, domestic, chargeable,
                purchasePrice, purchaseUnit, udiCode, quotaManaged, keyMonitored, createTime, updateTime,
                specModel, null, null);
    }

    public PendingProductApplicationRow(
            String no, String type, String product, String supplier, String applicant, String time,
            String status, String statusTone, boolean warning, String productCode,
            String changeSummary, String manufacturerName, String registrationNo,
            String contractCode, String firstCategory, String secondCategory, String thirdCategory,
            Boolean volumeBased, Boolean centralizedProcurement, Boolean domestic,
            Boolean chargeable, BigDecimal purchasePrice, String purchaseUnit, String udiCode,
            Boolean quotaManaged
    ) {
        this(no, type, product, supplier, applicant, time, status, statusTone, warning, productCode,
                changeSummary, manufacturerName, registrationNo, contractCode, firstCategory,
                secondCategory, thirdCategory, volumeBased, centralizedProcurement, domestic,
                chargeable, purchasePrice, purchaseUnit, udiCode, quotaManaged, false, null, null, null, null, null);
    }

    public PendingProductApplicationRow(
            String no,
            String type,
            String product,
            String supplier,
            String applicant,
            String time,
            String status,
            String statusTone,
            boolean warning,
            String productCode,
            String changeSummary
    ) {
        this(no, type, product, supplier, applicant, time, status, statusTone, warning, productCode, changeSummary,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }
}
