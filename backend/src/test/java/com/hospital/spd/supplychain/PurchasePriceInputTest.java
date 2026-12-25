package com.hospital.spd.supplychain;

import jakarta.validation.Validation;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PurchasePriceInputTest {
    @Test void rejectPricesThatWouldChangeWhenSavedBeforeRoundingLineTotal() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            for (var raw : List.of("0.0049999", "-0.01", "100000000000000")) {
                assertThat(validator.validate(order(raw))).as(raw).isNotEmpty();
            }
            for (var raw : List.of("0", "0.0050000", "99999999999999.999999")) {
                assertThat(validator.validate(order(raw))).as(raw).isEmpty();
            }
            assertThat(validator.validate(order(null))).isEmpty();
        }
    }

    private PurchaseOrderRequest order(String price) {
        var item = new PurchaseOrderItemRequest("P1", BigDecimal.ONE, "支",
                price == null ? null : new BigDecimal(price));
        return new PurchaseOrderRequest("供应商", "manual", null, List.of(item));
    }
}
