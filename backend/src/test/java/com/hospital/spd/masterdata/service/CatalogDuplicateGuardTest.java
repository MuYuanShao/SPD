package com.hospital.spd.masterdata.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class CatalogDuplicateGuardTest {
    @Test void sixFieldsRetainLegacySpecificationAndSeparateModels() {
        var db=mock(JdbcTemplate.class);
        var guard=new CatalogDuplicateGuard(db);
        guard.requireAvailable(new CatalogDuplicateGuard.Identity("针"," 5ml 【型号】 A ","甲","乙","证"),null);
        verify(db).queryForObject(contains("FROM product p"),eq(Integer.class),eq("针"),eq("5ml"),eq("A"),eq("甲"),eq("乙"),eq("证"));
        verify(db).queryForObject(contains("FROM pending_product_application"),eq(Integer.class),eq("针"),eq("5ml"),eq("A"),eq("甲"),eq("乙"),eq("证"));
        var old=new CatalogDuplicateGuard.Identity("针","5ml A","甲","乙","证");
        assertThat(old.specification()).isEqualTo("5ml A");
        assertThat(old.model()).isEmpty();
        assertThatThrownBy(()->new CatalogDuplicateGuard.Identity("针","【型号】B","甲","乙","证"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
