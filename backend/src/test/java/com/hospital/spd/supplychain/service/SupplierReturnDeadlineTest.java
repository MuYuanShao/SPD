package com.hospital.spd.supplychain.service;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SupplierReturnDeadlineTest {
    @Test void includesDeadlineAndRejectsFollowingDay() {
        var expiry = LocalDate.of(2027, 3, 31);
        var lastDay = LocalDate.of(2027, 2, 28);
        assertEquals(lastDay, StockReturnService.checkDeadline(expiry, 1, lastDay));
        var failure = assertThrows(IllegalArgumentException.class,
                () -> StockReturnService.checkDeadline(expiry, 1, lastDay.plusDays(1)));
        assertTrue(failure.getMessage().contains("2027-02-28"));
    }

    @Test void leapYearAndCalendarMonths() {
        var leapDay = LocalDate.of(2028, 2, 29);
        assertEquals(leapDay, StockReturnService.checkDeadline(LocalDate.of(2029, 3, 31), 13, leapDay));
        assertEquals(LocalDate.of(2027, 12, 31),
                StockReturnService.checkDeadline(LocalDate.of(2028, 3, 31), 3, leapDay.minusMonths(3)));
    }

    @Test void missingOrInvalidTermsAreRejected() {
        var date = LocalDate.of(2027, 1, 1);
        assertThrows(IllegalArgumentException.class, () -> StockReturnService.checkDeadline(null, 1, date));
        assertThrows(IllegalArgumentException.class, () -> StockReturnService.checkDeadline(date, null, date));
        assertThrows(IllegalArgumentException.class, () -> StockReturnService.checkDeadline(date, 0, date));
    }
}
