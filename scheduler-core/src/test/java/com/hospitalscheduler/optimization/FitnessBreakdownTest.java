package com.hospitalscheduler.optimization;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class FitnessBreakdownTest {

    @Test
    void copiesDiagnosticsWithoutChangingOrdering() {
        var ids = new HashSet<>(Set.of(1L, 2L));
        var detail = new FitnessBreakdown.ViolationDetail("test-rule", 2, ids);
        var details = new ArrayList<>(List.of(detail));
        var score = new FitnessBreakdown(2, 3, details);
        ids.clear();
        details.clear();
        assertEquals(Set.of(1L, 2L), score.violationDetails().get(0).requestIds());
        assertThrows(UnsupportedOperationException.class, () -> score.violationDetails().clear());
        assertThrows(UnsupportedOperationException.class, () -> detail.requestIds().clear());
        assertFalse(score.isBetterThan(new FitnessBreakdown(2, 3)));
        assertFalse(new FitnessBreakdown(2, 3).isBetterThan(score));
        assertTrue(new FitnessBreakdown(1, 100).isBetterThan(score));
        assertTrue(new FitnessBreakdown(2, 2).isBetterThan(score));
        assertTrue(new FitnessBreakdown(2, 3).violationDetails().isEmpty());
    }

    @Test
    void validatesDiagnosticCountsTotalsAndNulls() {
        assertThrows(IllegalArgumentException.class, () -> new FitnessBreakdown.ViolationDetail(" ", 1, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new FitnessBreakdown.ViolationDetail("rule", 0, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new FitnessBreakdown.ViolationDetail("rule", -1, Set.of()));
        assertThrows(NullPointerException.class, () -> new FitnessBreakdown.ViolationDetail(null, 1, Set.of()));
        assertThrows(NullPointerException.class, () -> new FitnessBreakdown.ViolationDetail("rule", 1, null));
        assertThrows(NullPointerException.class, () -> new FitnessBreakdown(0, 0, null));
        assertThrows(NullPointerException.class, () -> new FitnessBreakdown(0, 0, java.util.Arrays.asList((FitnessBreakdown.ViolationDetail) null)));
        var one = new FitnessBreakdown.ViolationDetail("rule", 1, Set.of(1L));
        assertThrows(IllegalArgumentException.class, () -> new FitnessBreakdown(2, 0, List.of(one)));
        assertThrows(IllegalArgumentException.class, () -> new FitnessBreakdown(0, 0, List.of(one)));
        assertDoesNotThrow(() -> new FitnessBreakdown(2, 0, List.of(one, one)));
        var huge = new FitnessBreakdown.ViolationDetail("rule", Integer.MAX_VALUE, Set.of());
        assertThrows(IllegalArgumentException.class, () -> new FitnessBreakdown(Integer.MAX_VALUE, 0, List.of(huge, huge)));
    }

    @Test
    void storesFitnessValues() {
        FitnessBreakdown fitness =
                new FitnessBreakdown(2, 15.5);

        assertEquals(2, fitness.hardViolations());
        assertEquals(15.5, fitness.softCost());
    }

    @Test
    void rejectsNegativeHardViolations() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new FitnessBreakdown(-1, 10.0)
        );
    }

    @Test
    void rejectsNegativeSoftCost() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new FitnessBreakdown(0, -5.0)
        );
    }

    @Test
    void rejectsInvalidSoftCost() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new FitnessBreakdown(
                        0, Double.NaN
                )
        );
    }


    @Test
    void fewerHardViolationsIsBetter() {
        FitnessBreakdown a = new FitnessBreakdown(0, 50);
        FitnessBreakdown b = new FitnessBreakdown(2, 10);

        assertTrue(a.isBetterThan(b));
        assertFalse(b.isBetterThan(a));
    }

    @Test
    void lowerSoftCostWinsWhenHardViolationsEqual() {
        FitnessBreakdown a = new FitnessBreakdown(0, 10);
        FitnessBreakdown b = new FitnessBreakdown(0, 20);

        assertTrue(a.isBetterThan(b));
    }

    @Test
    void equalFitnessIsNotBetter() {
        FitnessBreakdown a = new FitnessBreakdown(0, 10);
        FitnessBreakdown b = new FitnessBreakdown(0, 10);

        assertFalse(a.isBetterThan(b));
    }



}
