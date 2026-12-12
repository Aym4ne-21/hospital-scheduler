package com.hospitalscheduler.optimization;

import org.junit.jupiter.api.Test;
import java.time.LocalDateTime;
import static org.junit.jupiter.api.Assertions.*;

class QuarterHourGridTest {
    @Test void requiresQuarterHourWithNoSecondsOrNanos() {
        LocalDateTime midnight = LocalDateTime.of(2026, 11, 16, 0, 0);
        for (int minute = 0; minute < 24 * 60; minute++) {
            assertEquals(minute % 15 == 0, QuarterHourGrid.isAligned(midnight.plusMinutes(minute)));
        }
        assertFalse(QuarterHourGrid.isAligned(midnight.plusSeconds(1)));
        assertFalse(QuarterHourGrid.isAligned(midnight.plusNanos(1)));
    }
}
