package com.hospitalscheduler.experiments;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.OptionalDouble;

/**
 * Pure descriptive statistics and optimality-gap calculations for experiment runs.
 * Uses sample standard deviation (Bessel correction n - 1, matching PostgreSQL stddev_samp)
 * and Tukey median-of-halves quartiles (excluding the central element when n is odd).
 */
public final class StatisticsCalculator {

    private StatisticsCalculator() {
    }

    public record Summary(
            int count,
            double min,
            double q1,
            double median,
            double q3,
            double max,
            double mean,
            OptionalDouble sampleStdDev
    ) {
    }

    public record OptimumGap(
            boolean applicable,
            double absoluteGap,
            OptionalDouble relativeGapPercent
    ) {
        public static OptimumGap notApplicable() {
            return new OptimumGap(false, Double.NaN, OptionalDouble.empty());
        }
    }

    public static Summary summarize(List<Double> values) {
        Objects.requireNonNull(values, "Values list cannot be null");
        if (values.isEmpty()) {
            throw new IllegalArgumentException("Cannot compute statistics on an empty sample");
        }

        double[] sorted = new double[values.size()];
        double sum = 0.0;
        for (int i = 0; i < values.size(); i++) {
            Double v = values.get(i);
            if (v == null || !Double.isFinite(v)) {
                throw new IllegalArgumentException("Sample values must be non-null and finite");
            }
            sorted[i] = v;
            sum += v;
        }
        Arrays.sort(sorted);

        int n = sorted.length;
        double mean = sum / n;
        double min = sorted[0];
        double max = sorted[n - 1];
        double median = medianOfSlice(sorted, 0, n);

        double q1;
        double q3;
        if (n == 1) {
            q1 = sorted[0];
            q3 = sorted[0];
        } else {
            int mid = n / 2;
            q1 = medianOfSlice(sorted, 0, mid);
            int upperStart = (n % 2 == 0) ? mid : mid + 1;
            q3 = medianOfSlice(sorted, upperStart, n);
        }

        OptionalDouble sampleStdDev;
        if (n < 2) {
            sampleStdDev = OptionalDouble.empty();
        } else {
            double sumSquaredDiff = 0.0;
            for (double value : sorted) {
                double diff = value - mean;
                sumSquaredDiff += diff * diff;
            }
            sampleStdDev = OptionalDouble.of(Math.sqrt(sumSquaredDiff / (n - 1)));
        }

        return new Summary(n, min, q1, median, q3, max, mean, sampleStdDev);
    }

    /**
     * Computes the gap to a certified optimal soft cost S*.
     * Returns notApplicable when the candidate is infeasible (hardViolations > 0) or S* is unknown.
     * When S* == 0.0, reports the absolute gap only (relative gap is undefined).
     */
    public static OptimumGap computeGap(int hardViolations, double softCost, Double certifiedOptimumSoftCost) {
        if (hardViolations < 0 || !Double.isFinite(softCost) || softCost < 0) {
            throw new IllegalArgumentException("Invalid fitness values");
        }
        if (hardViolations > 0 || certifiedOptimumSoftCost == null || !Double.isFinite(certifiedOptimumSoftCost)) {
            return OptimumGap.notApplicable();
        }

        double absoluteGap = softCost - certifiedOptimumSoftCost;
        if (certifiedOptimumSoftCost == 0.0) {
            return new OptimumGap(true, absoluteGap, OptionalDouble.empty());
        }

        double relativePercent = (absoluteGap / Math.abs(certifiedOptimumSoftCost)) * 100.0;
        return new OptimumGap(true, absoluteGap, OptionalDouble.of(relativePercent));
    }

    private static double medianOfSlice(double[] sorted, int fromInclusive, int toExclusive) {
        int length = toExclusive - fromInclusive;
        int mid = fromInclusive + length / 2;
        if (length % 2 == 1) {
            return sorted[mid];
        }
        return (sorted[mid - 1] + sorted[mid]) / 2.0;
    }

}