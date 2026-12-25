package com.hospital.spd.masterdata.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class PurchaseStopJob {
    private final JdbcTemplate db;
    private final ProductService products;

    public PurchaseStopJob(JdbcTemplate db, ProductService products) {
        this.db=db;
        this.products=products;
    }

    @Scheduled(fixedDelayString="${spd.purchase-stop.check-delay-ms:60000}",initialDelay=60000)
    public void checkDepletedProducts() {
        var candidates=db.queryForList("""
                SELECT product_id,product_code FROM product
                 WHERE deleted=0 AND status=1 AND purchase_stopped_at IS NOT NULL ORDER BY product_id
                """);
        for (var product:candidates) {
            products.disableDepletedProduct(((Number)product.get("product_id")).longValue(),(String)product.get("product_code"));
        }
    }
}
