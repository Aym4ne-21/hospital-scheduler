package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.genetic.LocalSearchContext;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class SharedIntegrationContractsTest {
    private final LocalDate monday = LocalDate.of(2026, 11, 16);
    private OptimizationRequest request(FitnessEvaluator evaluator, RunControl control, int iterations) {
        Doctor d = new Doctor(1, "Doctor", "Cardiology", List.of(), List.of());
        Room r = new Room(1, "Room", Set.of());
        AppointmentRequest a = new AppointmentRequest(1, new Patient(1, "Patient"), "Cardiology", 30, 1, List.of(), Set.of());
        OptimizationProblem p = new OptimizationProblem(List.of(d), List.of(r), List.of(a));
        Schedule seed = new GreedyScheduleConstructor(monday).createSeed(p, List.of());
        return new OptimizationRequest(p, new OptimizationParameters(42, iterations), evaluator, seed, Set.of(1L),
                new StoppingPolicy(iterations, Optional.empty(), OptionalInt.empty()), control);
    }
    private OptimizationRunTracker tracker(OptimizationRequest request) {
        return OptimizationRunTracker.start(UUID.randomUUID(), request.runControl(), request.initialSchedule(), new FitnessBreakdown(1, 10), p -> { });
    }
    @Test void registryKeepsIdsCreatesIndependentEnginesAndRejectsUnsupportedOptions() {
        OptimizerRegistry registry = OptimizerRegistry.implemented();
        assertEquals(List.of("bb.v1", "ga.v1", "greedy.v1", "hc.v1", "memetic.v1", "sa.v1", "tabu.v1"), registry.algorithms().stream().map(a -> a.code()).toList());
        assertNotSame(registry.create("greedy.v1", monday, "{}"), registry.create("greedy.v1", monday, "{}"));
        assertThrows(IllegalArgumentException.class, () -> registry.create("missing.v1", monday, "{}"));
        assertThrows(IllegalArgumentException.class, () -> registry.create("greedy.v1", monday, "{\"ignored\":1}"));
        var registration = new OptimizerRegistry.Registration<>(registry.algorithm("greedy.v1"),
                (String json) -> { if (!json.equals("{\"example\":3}")) throw new IllegalArgumentException("Invalid typed config"); return 3; },
                (LocalDate day, Integer value) -> registry.create("greedy.v1", day, value == 3 ? "{}" : "invalid"));
        assertEquals("Greedy", new OptimizerRegistry(List.of(registration)).create("greedy.v1", monday, "{\"example\":3}").getName());
        assertThrows(IllegalArgumentException.class, () -> new OptimizerRegistry(List.of(registration, registration)));
    }
    @Test void localQuotaCountsEveryEvaluationAndRetainsPartialBest() {
        AtomicInteger calls = new AtomicInteger();
        OptimizationRequest request = request((p, s) -> { calls.incrementAndGet(); return new FitnessBreakdown(0, 1); }, new RunControl(), 10);
        OptimizationRunTracker tracker = tracker(request);
        LocalSearchContext context = LocalSearchContext.bounded(request, new Neighborhood(monday), new Random(42), tracker, 1);
        assertTrue(context.evaluate(request.initialSchedule()).isPresent());
        assertTrue(context.evaluate(request.initialSchedule()).isEmpty());
        assertEquals(1, calls.get()); assertEquals(1, context.evaluationCount());
        OptimizationResult result = tracker.finish(OptimizationStatus.FEASIBLE, StoppingPolicy.StopReason.COMPLETED);
        assertEquals(2, result.evaluationCount()); assertEquals(0, result.completedIterations());
        assertEquals(1, result.bestFitness().softCost()); assertEquals(2, result.history().size());
    }
    @Test void globalBudgetAndCancellationPreventEvaluations() {
        OptimizationRequest zero = request((p,s) -> fail("Budget exhausted"), new RunControl(), 0);
        LocalSearchContext a = LocalSearchContext.bounded(zero, new Neighborhood(monday), new Random(1), tracker(zero), 10);
        assertTrue(a.evaluate(zero.initialSchedule()).isEmpty());
        assertEquals(StoppingPolicy.StopReason.ITERATION_LIMIT, a.stopReason().orElseThrow());
        RunControl control = new RunControl(); control.cancel();
        OptimizationRequest cancelled = request((p,s) -> fail("Cancelled"), control, 10);
        LocalSearchContext b = LocalSearchContext.bounded(cancelled, new Neighborhood(monday), new Random(1), tracker(cancelled), 10);
        assertFalse(b.checkpoint()); assertEquals(StoppingPolicy.StopReason.CANCELLED, b.stopReason().orElseThrow());
    }
    @Test void rejectsChangedLockBeforeScoringAndPreservesInterruption() {
        OptimizationRequest r = request((p,s) -> fail("Invalid lock"), new RunControl(), 10);
        LocalSearchContext c = LocalSearchContext.bounded(r, new Neighborhood(monday), new Random(1), tracker(r), 10);
        Schedule moved = new MoveDescriptor.MoveAppointment(1, monday.atTime(8,0)).applyTo(r.initialSchedule(), r.problem(), Set.of());
        assertThrows(IllegalArgumentException.class, () -> c.evaluate(moved));
        assertEquals(0, c.evaluationCount());
        Thread.currentThread().interrupt();
        try { assertFalse(c.checkpoint()); assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(StoppingPolicy.StopReason.INTERRUPTED, c.stopReason().orElseThrow()); }
        finally { Thread.interrupted(); }
    }
    @Test void evaluationCrossingDeadlineIsRecordedBeforeTheNextCheckpointStops() {
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        RunControl control = new RunControl(clock::get);
        OptimizationRequest base = request((p,s) -> { clock.set(100); return new FitnessBreakdown(0, 0); }, control, 10);
        OptimizationRequest r = new OptimizationRequest(base.problem(), base.parameters(), base.fitnessEvaluator(), base.initialSchedule(), base.lockedRequestIds(),
                new StoppingPolicy(10, Optional.of(Duration.ofNanos(100)), OptionalInt.empty()), control);
        OptimizationRunTracker tracker = tracker(r);
        LocalSearchContext c = LocalSearchContext.bounded(r, new Neighborhood(monday), new Random(1), tracker, 10);
        assertTrue(c.evaluate(r.initialSchedule()).isPresent());
        assertFalse(c.checkpoint()); assertEquals(StoppingPolicy.StopReason.TIME_LIMIT, c.stopReason().orElseThrow());
        assertEquals(0, tracker.bestFitness().hardViolations());
    }
    @Test void zeroLocalQuotaAndGlobalStagnationHaveDifferentReasons() {
        OptimizationRequest r = request((p,s) -> fail("No evaluation allowed"), new RunControl(), 10);
        LocalSearchContext local = LocalSearchContext.bounded(r, new Neighborhood(monday), new Random(1), tracker(r), 0);
        assertFalse(local.checkpoint()); assertTrue(local.stopReason().isEmpty());
        OptimizationRequest stagnant = new OptimizationRequest(r.problem(), r.parameters(), r.fitnessEvaluator(), r.initialSchedule(), r.lockedRequestIds(),
                new StoppingPolicy(10, Optional.empty(), OptionalInt.of(0)), r.runControl());
        LocalSearchContext global = LocalSearchContext.bounded(stagnant, new Neighborhood(monday), new Random(1), tracker(stagnant), 10);
        assertFalse(global.checkpoint()); assertEquals(StoppingPolicy.StopReason.STAGNATION_LIMIT, global.stopReason().orElseThrow());
    }
    @Test void cancellationDuringEvaluationRetainsScoredChild() {
        RunControl control = new RunControl();
        OptimizationRequest r = request((p,s) -> { control.cancel(); return new FitnessBreakdown(0, 2); }, control, 10);
        OptimizationRunTracker tracker = tracker(r);
        LocalSearchContext c = LocalSearchContext.bounded(r, new Neighborhood(monday), new Random(1), tracker, 10);
        assertTrue(c.evaluate(r.initialSchedule()).isPresent()); assertFalse(c.checkpoint());
        assertEquals(StoppingPolicy.StopReason.CANCELLED, c.stopReason().orElseThrow());
        assertEquals(2, tracker.bestFitness().softCost()); assertEquals(1, c.evaluationCount());
    }
    @Test void pauseWaitsWithoutScoringAndExcludesPausedTime() throws Exception {
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        RunControl control = new RunControl(clock::get); control.pause();
        AtomicInteger calls = new AtomicInteger();
        OptimizationRequest r = request((p,s) -> { calls.incrementAndGet(); return new FitnessBreakdown(0, 0); }, control, 10);
        LocalSearchContext context = LocalSearchContext.bounded(r, new Neighborhood(monday), new Random(1), tracker(r), 1);
        java.util.concurrent.FutureTask<Boolean> task = new java.util.concurrent.FutureTask<>(() -> context.evaluate(r.initialSchedule()).isPresent());
        Thread worker = new Thread(task);
        worker.start();
        try {
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
            while (worker.getState() != Thread.State.WAITING && !task.isDone() && System.nanoTime() < deadline) Thread.yield();
            assertEquals(Thread.State.WAITING, worker.getState()); assertEquals(0, calls.get());
            clock.set(100); assertEquals(Duration.ZERO, control.activeTime());
            control.resume(); assertTrue(task.get(2, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(Duration.ZERO, control.activeTime()); assertEquals(1, calls.get());
        } finally { control.cancel(); worker.interrupt(); worker.join(2000); }
    }
}
