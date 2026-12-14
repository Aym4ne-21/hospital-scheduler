package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Schedule;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static com.hospitalscheduler.optimization.OptimizationStatus.*;
import static com.hospitalscheduler.optimization.StoppingPolicy.StopReason.*;

class OptimizationResultTest {
    private final Schedule schedule = new Schedule(List.of());

    private OptimizationResult result(OptimizationStatus status, StoppingPolicy.StopReason reason, int hard) {
        var fitness = new FitnessBreakdown(hard, 0);
        return new OptimizationResult(schedule, fitness, List.of(fitness), status, reason,
                0, 1, Duration.ZERO, Duration.ZERO);
    }

    @Test
    void separatesFeasibilityFromTerminationAndValidatesAllStatusReasonPairs() {
        for (var status : OptimizationStatus.values()) {
            boolean feasible = status == FEASIBLE || status == OPTIMAL;
            boolean proof = status == OPTIMAL || status == INFEASIBLE;
            for (var reason : StoppingPolicy.StopReason.values()) {
                if (proof && reason != EXHAUSTIVE_SEARCH) {
                    assertThrows(IllegalArgumentException.class, () -> result(status, reason, feasible ? 0 : 1));
                } else {
                    assertDoesNotThrow(() -> result(status, reason, feasible ? 0 : 1));
                }
                assertThrows(IllegalArgumentException.class, () -> result(status, reason, feasible ? 1 : 0));
            }
        }
    }

    @Test
    void defensivelyCopiesHistory() {
        var fitness = new FitnessBreakdown(0, 0);
        var history = new ArrayList<>(List.of(fitness));
        var result = new OptimizationResult(schedule, fitness, history, FEASIBLE, COMPLETED,
                2, 4, Duration.ofNanos(5), Duration.ofNanos(105));
        history.clear();
        assertEquals(List.of(fitness), result.history());
        assertThrows(UnsupportedOperationException.class, () -> result.history().clear());
        assertEquals(2, result.completedIterations());
        assertEquals(4, result.evaluationCount());
    }

    @Test
    void rejectsInvalidMetadataAndRequiredNulls() {
        var fitness = new FitnessBreakdown(0, 0);
        assertAll(
                () -> assertThrows(IllegalArgumentException.class, () -> new OptimizationResult(schedule, fitness, List.of(), FEASIBLE, COMPLETED, -1, 1, Duration.ZERO, Duration.ZERO)),
                () -> assertThrows(IllegalArgumentException.class, () -> new OptimizationResult(schedule, fitness, List.of(), FEASIBLE, COMPLETED, 0, -1, Duration.ZERO, Duration.ZERO)),
                () -> assertThrows(IllegalArgumentException.class, () -> new OptimizationResult(schedule, fitness, List.of(), FEASIBLE, COMPLETED, 0, 1, Duration.ofNanos(-1), Duration.ZERO)),
                () -> assertThrows(IllegalArgumentException.class, () -> new OptimizationResult(schedule, fitness, List.of(), FEASIBLE, COMPLETED, 0, 1, Duration.ZERO, Duration.ofNanos(-1))),
                () -> assertThrows(IllegalArgumentException.class, () -> new OptimizationResult(schedule, fitness, List.of(), FEASIBLE, COMPLETED, 0, 1, Duration.ofNanos(1), Duration.ZERO)),
                () -> assertThrows(NullPointerException.class, () -> new OptimizationResult(null, fitness, List.of(), FEASIBLE, COMPLETED, 0, 1, Duration.ZERO, Duration.ZERO)),
                () -> assertThrows(NullPointerException.class, () -> new OptimizationResult(schedule, null, List.of(), FEASIBLE, COMPLETED, 0, 1, Duration.ZERO, Duration.ZERO)),
                () -> assertThrows(NullPointerException.class, () -> new OptimizationResult(schedule, fitness, null, FEASIBLE, COMPLETED, 0, 1, Duration.ZERO, Duration.ZERO)),
                () -> assertThrows(NullPointerException.class, () -> new OptimizationResult(schedule, fitness, List.of(), null, COMPLETED, 0, 1, Duration.ZERO, Duration.ZERO)),
                () -> assertThrows(NullPointerException.class, () -> new OptimizationResult(schedule, fitness, List.of(), FEASIBLE, null, 0, 1, Duration.ZERO, Duration.ZERO)),
                () -> assertThrows(NullPointerException.class, () -> new OptimizationResult(schedule, fitness, List.of(), FEASIBLE, COMPLETED, 0, 1, null, Duration.ZERO)),
                () -> assertThrows(NullPointerException.class, () -> new OptimizationResult(schedule, fitness, List.of(), FEASIBLE, COMPLETED, 0, 1, Duration.ZERO, null)));
    }

    @Test
    void trackerRejectsStatusThatDoesNotMatchRetainedGlobalBest() {
        var tracker = OptimizationRunTracker.start(UUID.randomUUID(), new RunControl(() -> 0), schedule,
                new FitnessBreakdown(1, 0), ignored -> {});
        tracker.recordEvaluation(schedule, new FitnessBreakdown(0, 5));
        tracker.recordEvaluation(schedule, new FitnessBreakdown(2, 0));
        assertThrows(IllegalArgumentException.class, () -> tracker.finish(NO_FEASIBLE_SOLUTION_FOUND, COMPLETED));
        var result = tracker.finish(FEASIBLE, COMPLETED);
        assertEquals(new FitnessBreakdown(0, 5), result.bestFitness());
        assertEquals(3, result.evaluationCount());
        assertEquals(0, result.completedIterations());
        assertEquals(List.of(new FitnessBreakdown(1, 0), new FitnessBreakdown(0, 5)), result.history());
    }
}
