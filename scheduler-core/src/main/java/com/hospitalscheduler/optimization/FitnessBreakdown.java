package com.hospitalscheduler.optimization;

import java.util.List;
import java.util.Objects;
import java.util.Set;

public record FitnessBreakdown(
        int hardViolations,
        double softCost,
        List<ViolationDetail> violationDetails
) {
    public FitnessBreakdown {
        if (hardViolations < 0) {
            throw new IllegalArgumentException(
                    "Hard violations cannot be negative"
            );
        }

        if (!Double.isFinite(softCost) || softCost < 0) {
            throw new IllegalArgumentException(
                    "Soft cost must be finite and non-negative"
            );
        }
        violationDetails = List.copyOf(violationDetails);
        // Empty means diagnostics were not supplied. Nonempty diagnostics must be complete.
        long total = violationDetails.stream().mapToLong(ViolationDetail::count).sum();
        if (!violationDetails.isEmpty() && total != hardViolations) {
            throw new IllegalArgumentException("Diagnostic counts must sum to the hard violation total");
        }
    }

    public FitnessBreakdown(int hardViolations, double softCost) {
        this(hardViolations, softCost, List.of());
    }

    /** Constraint IDs and counting conventions are supplied by the evaluator, not defined here. */
    public record ViolationDetail(String constraintId, int count, Set<Long> requestIds) {
        public ViolationDetail {
            Objects.requireNonNull(constraintId);
            if (constraintId.isBlank() || count <= 0) {
                throw new IllegalArgumentException("Constraint ID must be nonblank and count positive");
            }
            requestIds = Set.copyOf(requestIds);
        }
    }

    public boolean isBetterThan(FitnessBreakdown other) {
        if (other == null) {
            throw new IllegalArgumentException(
                    "Other fitness cannot be null"
            );
        }

        if (this.hardViolations != other.hardViolations) {
            return this.hardViolations < other.hardViolations;
        }

        return this.softCost < other.softCost;
    }

}
