package com.hospitalscheduler.experiments;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatisticsCalculatorTest {

    private static final double EPSILON = 1e-9;

    @Test
    void summarizesOddSampleWithKnownMeanSampleStdDevAndQuartiles() {
        // Unsorted input [5, 1, 4, 2, 3] -> sorted [1, 2, 3, 4, 5]
        // Mean = 3.0, sample variance = (4+1+0+1+4)/4 = 2.5, sample SD = sqrt(2.5)
        // Median = 3.0, lower half [1, 2] -> Q1 = 1.5, upper half [4, 5] -> Q3 = 4.5
        StatisticsCalculator.Summary summary = StatisticsCalculator.summarize(
                List.of(5.0, 1.0, 4.0, 2.0, 3.0)
        );

        assertEquals(5, summary.count());
        assertEquals(1.0, summary.min(), EPSILON);
        assertEquals(1.5, summary.q1(), EPSILON);
        assertEquals(3.0, summary.median(), EPSILON);
        assertEquals(4.5, summary.q3(), EPSILON);
        assertEquals(5.0, summary.max(), EPSILON);
        assertEquals(3.0, summary.mean(), EPSILON);
        assertTrue(summary.sampleStdDev().isPresent());
        assertEquals(Math.sqrt(2.5), summary.sampleStdDev().getAsDouble(), EPSILON);
    }

    @Test
    void summarizesEvenSampleQuartilesCorrectly() {
        // Sorted [10, 20, 30, 40]: Q1 = 15, median = 25, Q3 = 35
        StatisticsCalculator.Summary summary = StatisticsCalculator.summarize(
                List.of(30.0, 10.0, 40.0, 20.0)
        );

        assertEquals(4, summary.count());
        assertEquals(15.0, summary.q1(), EPSILON);
        assertEquals(25.0, summary.median(), EPSILON);
        assertEquals(35.0, summary.q3(), EPSILON);
        assertEquals(25.0, summary.mean(), EPSILON);
    }

    @Test
    void singletonSampleHasEmptySampleStdDevAndEqualQuartiles() {
        StatisticsCalculator.Summary summary = StatisticsCalculator.summarize(List.of(7.0));

        assertEquals(1, summary.count());
        assertEquals(7.0, summary.min(), EPSILON);
        assertEquals(7.0, summary.q1(), EPSILON);
        assertEquals(7.0, summary.median(), EPSILON);
        assertEquals(7.0, summary.q3(), EPSILON);
        assertEquals(7.0, summary.max(), EPSILON);
        assertTrue(summary.sampleStdDev().isEmpty());
    }

    @Test
    void rejectsEmptyOrNonFiniteSamples() {
        assertThrows(IllegalArgumentException.class, () -> StatisticsCalculator.summarize(List.of()));
        assertThrows(IllegalArgumentException.class, () -> StatisticsCalculator.summarize(List.of(1.0, Double.NaN)));
        assertThrows(IllegalArgumentException.class, () -> StatisticsCalculator.summarize(List.of(1.0, Double.POSITIVE_INFINITY)));
    }

    @Test
    void computesRelativeAndAbsoluteGapForNonZeroOptimum() {
        StatisticsCalculator.OptimumGap gap = StatisticsCalculator.computeGap(0, 12.5, 10.0);

        assertTrue(gap.applicable());
        assertEquals(2.5, gap.absoluteGap(), EPSILON);
        assertTrue(gap.relativeGapPercent().isPresent());
        assertEquals(25.0, gap.relativeGapPercent().getAsDouble(), EPSILON);
    }

    @Test
    void usesAbsoluteGapOnlyWhenCertifiedOptimumIsZero() {
        StatisticsCalculator.OptimumGap gap = StatisticsCalculator.computeGap(0, 4.0, 0.0);

        assertTrue(gap.applicable());
        assertEquals(4.0, gap.absoluteGap(), EPSILON);
        assertTrue(gap.relativeGapPercent().isEmpty());
    }

    @Test
    void gapIsNotApplicableWhenCandidateHasHardViolationsOrUnknownOptimum() {
        assertFalse(StatisticsCalculator.computeGap(1, 0.0, 10.0).applicable());
        assertFalse(StatisticsCalculator.computeGap(0, 5.0, null).applicable());
    }
}