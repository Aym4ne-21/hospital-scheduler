package com.hospitalscheduler.optimization;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;

/** Immutable limits checked cooperatively by the worker. */
public record StoppingPolicy(
        int maxIterations,
        Optional<Duration> maxActiveTime,
        OptionalInt maxStagnantIterations
) {
    public enum StopReason {
        TIME_LIMIT,
        ITERATION_LIMIT,
        STAGNATION_LIMIT,
        COMPLETED,
        LOCAL_OPTIMUM,
        /** A completed certifying exact search, including correctly completed branch-and-bound. */
        EXHAUSTIVE_SEARCH,
        CANCELLED,
        INTERRUPTED
    }

    public StoppingPolicy {
        Objects.requireNonNull(maxActiveTime, "Active-time limit is required, even if empty");
        Objects.requireNonNull(maxStagnantIterations, "Stagnation limit is required, even if empty");
        if (maxIterations < 0 || maxStagnantIterations.orElse(0) < 0
                || maxActiveTime.orElse(Duration.ZERO).isNegative()) {
            throw new IllegalArgumentException("Stopping limits must be nonnegative");
        }
    }

    /**
     * Iteration zero denotes the initial best. Update the last-improvement index
     * only when a completed iteration strictly improves the global best.
     */
    public Optional<StopReason> stopReason(
            int completedIterations, int lastImprovementIteration, Duration activeTime
    ) {
        if (lastImprovementIteration < 0 || lastImprovementIteration > completedIterations) {
            throw new IllegalArgumentException("Last improvement must be between zero and the completed iteration count");
        }
        if (activeTime.isNegative()) {
            throw new IllegalArgumentException("Active time must be nonnegative");
        }
        if (maxActiveTime.isPresent() && activeTime.compareTo(maxActiveTime.get()) >= 0) {
            return Optional.of(StopReason.TIME_LIMIT);
        }
        if (completedIterations >= maxIterations) {
            return Optional.of(StopReason.ITERATION_LIMIT);
        }
        if (maxStagnantIterations.isPresent()
                && completedIterations - lastImprovementIteration >= maxStagnantIterations.getAsInt()) {
            return Optional.of(StopReason.STAGNATION_LIMIT);
        }
        return Optional.empty();
    }
}
