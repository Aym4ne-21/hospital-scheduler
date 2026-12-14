package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Schedule;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record OptimizationProgress(
        int iteration,
        FitnessBreakdown bestFitness,
        Optional<RunDetails> runDetails
) {
    public OptimizationProgress {
        if (iteration < 0) {
            throw new IllegalArgumentException(
                    "Iteration cannot be negative"
            );
        }

        Objects.requireNonNull(bestFitness);
        Objects.requireNonNull(runDetails);
    }

    public OptimizationProgress(int iteration, FitnessBreakdown bestFitness) {
        this(iteration, bestFitness, Optional.empty());
    }

    public int hardViolations() {
        return bestFitness.hardViolations();
    }

    public record RunDetails(UUID runId, long evaluationCount, Duration activeElapsed, Schedule bestSchedule) {
        public RunDetails {
            Objects.requireNonNull(runId);
            Objects.requireNonNull(activeElapsed);
            Objects.requireNonNull(bestSchedule);
            if (evaluationCount < 0 || activeElapsed.isNegative()) {
                throw new IllegalArgumentException("Evaluation count and active elapsed time must be nonnegative");
            }
        }
    }
}
