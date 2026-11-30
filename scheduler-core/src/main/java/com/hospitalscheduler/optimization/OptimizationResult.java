package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Schedule;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

public record OptimizationResult(
        Schedule bestSchedule,
        FitnessBreakdown bestFitness,
        List<FitnessBreakdown> history,
        OptimizationStatus status,
        StoppingPolicy.StopReason stopReason,
        int completedIterations,
        long evaluationCount,
        Duration activeElapsed,
        Duration wallElapsed
) {
    public OptimizationResult {
        Objects.requireNonNull(bestSchedule);
        Objects.requireNonNull(bestFitness);
        Objects.requireNonNull(history);
        Objects.requireNonNull(status);
        Objects.requireNonNull(stopReason);
        Objects.requireNonNull(activeElapsed);
        Objects.requireNonNull(wallElapsed);
        if (completedIterations < 0 || evaluationCount < 0 || activeElapsed.isNegative()
                || wallElapsed.isNegative() || activeElapsed.compareTo(wallElapsed) > 0) {
            throw new IllegalArgumentException("Invalid execution counters or elapsed times");
        }
        boolean feasibleStatus = status == OptimizationStatus.FEASIBLE || status == OptimizationStatus.OPTIMAL;
        if (feasibleStatus != (bestFitness.hardViolations() == 0)) {
            throw new IllegalArgumentException("Solution status must match the retained best fitness");
        }
        if ((status == OptimizationStatus.OPTIMAL || status == OptimizationStatus.INFEASIBLE)
                && stopReason != StoppingPolicy.StopReason.EXHAUSTIVE_SEARCH) {
            throw new IllegalArgumentException("Proof status requires a completed certifying exact search");
        }

        history = List.copyOf(history);
    }
}
