package com.hospitalscheduler.optimization;

import java.time.LocalDateTime;

/** Alignment predicate for the shared 15-minute civil-time grid. */
public final class QuarterHourGrid {
    private QuarterHourGrid() { }

    public static boolean isAligned(LocalDateTime value) {
        return value.getMinute() % 15 == 0 && value.getSecond() == 0 && value.getNano() == 0;
    }
}
