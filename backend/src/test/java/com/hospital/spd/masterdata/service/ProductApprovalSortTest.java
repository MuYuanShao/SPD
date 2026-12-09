package com.hospital.spd.masterdata.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ProductApprovalSortTest {
    @Test
    void sortsAdditionalProductNames() {
        assertThat(ProductApprovalSort.orderBy("genericName", "asc")).contains("a.generic_name");
        assertThat(ProductApprovalSort.orderBy("aliasName", "desc")).contains("a.alias_name");
    }

    @Test
    void rejectsUnknownFieldsAndDirections() {
        assertThat(ProductApprovalSort.orderBy("a.purchase_price", "desc"))
                .isEqualTo("a.submit_time DESC, a.application_id DESC");
        assertThat(ProductApprovalSort.orderBy("purchasePrice", "desc, a.application_id"))
                .isEqualTo("a.submit_time DESC, a.application_id DESC");
        assertThat(ProductApprovalSort.orderBy(null, null))
                .isEqualTo("a.submit_time DESC, a.application_id DESC");
    }

    @Test
    void keepsMissingPricesLastAndUsesTheSameTiebreakerInBothDirections() {
        assertThat(ProductApprovalSort.orderBy("purchasePrice", "asc"))
                .isEqualTo("(a.purchase_price) IS NULL ASC, a.purchase_price ASC, a.application_id DESC");
        assertThat(ProductApprovalSort.orderBy("purchasePrice", "desc"))
                .isEqualTo("(a.purchase_price) IS NULL ASC, a.purchase_price DESC, a.application_id DESC");
    }
}
