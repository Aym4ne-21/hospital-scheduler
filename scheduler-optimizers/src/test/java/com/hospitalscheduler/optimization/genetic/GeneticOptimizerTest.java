package com.hospitalscheduler.optimization.genetic;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.common.EvaluatedSchedule;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static com.hospitalscheduler.optimization.genetic.GeneticTestInputs.*;
import static org.junit.jupiter.api.Assertions.*;

class GeneticOptimizerTest {
    private GeneticConfig config(int size, int elites, double fraction, int quota) {
        return GeneticTestInputs.config(GeneticConfig.Initialization.RANDOM, GeneticConfig.Selection.TOURNAMENT,
                GeneticConfig.Crossover.UNIFORM, size, elites, 0, fraction, quota);
    }
    @Test void initializationModesUseGreedyAndRandomWithoutChangingLocks() {
        for (GeneticConfig.Initialization mode : GeneticConfig.Initialization.values()) {
            var r = request(new DefaultFitnessEvaluator(), 10, Set.of(1L), new RunControl());
            var h = harness(r, new Random(42), 100);
            var c = GeneticTestInputs.config(mode, GeneticConfig.Selection.TOURNAMENT, GeneticConfig.Crossover.UNIFORM, 4, 1, 0, 0, 0);
            var population = PopulationFactory.create(h.initial(), c, MONDAY, h.context(), r.fitnessEvaluator(), h.tracker());
            assertEquals(4, population.size()); assertSame(h.initial(), population.get(0));
            for (var e : population) {
                assertTrue(ScheduleCompletenessValidator.isComplete(r.problem(), e.schedule()));
                var lock = e.schedule().getAppointments().stream().filter(a -> a.getRequest().getId() == 1).findFirst().orElseThrow();
                assertSame(GeneticOperators.ordered(r.initialSchedule()).get(0), lock);
                assertEquals(r.fitnessEvaluator().evaluate(r.problem(), e.schedule()), e.fitness());
            }
            if (mode != GeneticConfig.Initialization.RANDOM) {
                assertEquals(0, population.get(1).fitness().hardViolations());
                assertNotEquals(CanonicalScheduleSerializer.serialize(r.initialSchedule()), CanonicalScheduleSerializer.serialize(population.get(1).schedule()));
            }
            if (mode == GeneticConfig.Initialization.GREEDY) assertNotEquals(CanonicalScheduleSerializer.serialize(population.get(1).schedule()), CanonicalScheduleSerializer.serialize(population.get(2).schedule()));
            if (mode == GeneticConfig.Initialization.MIXED) assertNotEquals(CanonicalScheduleSerializer.serialize(population.get(1).schedule()), CanonicalScheduleSerializer.serialize(population.get(3).schedule()));
            if (mode != GeneticConfig.Initialization.GREEDY) assertNotSame(population.get(0).schedule(), population.get(2).schedule());
        }
    }
    @Test void everyVariantIsDeterministicAndCountsGenerationsSeparatelyFromEvaluations() {
        for (GeneticConfig.Selection selection : GeneticConfig.Selection.values()) {
            for (GeneticConfig.Crossover crossover : GeneticConfig.Crossover.values()) {
                var c = GeneticTestInputs.config(GeneticConfig.Initialization.MIXED, selection, crossover, 4, 1, 2, 0, 0);
                List<OptimizationProgress> events = new ArrayList<>();
                var first = new GeneticOptimizer(MONDAY, c).optimize(request(new DefaultFitnessEvaluator(), 3, Set.of(1L), new RunControl()), events::add);
                var second = new GeneticOptimizer(MONDAY, c).optimize(request(new DefaultFitnessEvaluator(), 3, Set.of(1L), new RunControl()), p -> { });
                assertEquals(3, first.completedIterations()); assertEquals(StoppingPolicy.StopReason.ITERATION_LIMIT, first.stopReason());
                assertTrue(first.evaluationCount() > first.completedIterations());
                assertEquals(first.evaluationCount(), second.evaluationCount()); assertEquals(first.history(), second.history());
                assertEquals(CanonicalScheduleSerializer.serialize(first.bestSchedule()), CanonicalScheduleSerializer.serialize(second.bestSchedule()));
                assertEquals(first.evaluationCount(), events.get(events.size() - 1).runDetails().orElseThrow().evaluationCount());
            }
        }
    }
    @Test void singletonAndAllElitePopulationsTerminateAtGenerationBudget() {
        for (int size : List.of(1, 2)) {
            var result = new GeneticOptimizer(MONDAY, config(size, size, 0, 0))
                    .optimize(request(new DefaultFitnessEvaluator(), 2, Set.of(1L, 2L), new RunControl()), p -> { });
            assertEquals(2, result.completedIterations());
            assertEquals(StoppingPolicy.StopReason.ITERATION_LIMIT, result.stopReason());
        }
    }
    @Test void zeroProbabilitiesProduceClonesWithoutExtraOperatorEvaluations() {
        var c = new GeneticConfig(1, GeneticConfig.Initialization.RANDOM, GeneticConfig.Selection.ROULETTE, 1,
                GeneticConfig.Crossover.ONE_POINT, 0, 0, 0, 0, 1, 0, 0);
        var r = request(new DefaultFitnessEvaluator(), 2, Set.of(), new RunControl());
        var result = new GeneticOptimizer(MONDAY, c).optimize(r, p -> { });
        assertEquals(3, result.evaluationCount()); assertSame(r.initialSchedule(), result.bestSchedule());
    }
    @Test void zeroBudgetAndPreCancelledRunsScoreOnlyBaseline() {
        var zero = new GeneticOptimizer(MONDAY).optimize(request(new DefaultFitnessEvaluator(), 0, Set.of(), new RunControl()), p -> { });
        assertEquals(1, zero.evaluationCount()); assertEquals(0, zero.completedIterations());
        RunControl control = new RunControl(); control.cancel();
        var cancelled = new GeneticOptimizer(MONDAY).optimize(request(new DefaultFitnessEvaluator(), 10, Set.of(), control), p -> { });
        assertEquals(1, cancelled.evaluationCount()); assertEquals(StoppingPolicy.StopReason.CANCELLED, cancelled.stopReason());
    }
    @Test void cancellationDuringInitializationRetainsPartialBestAndExactEvaluationCount() {
        RunControl control = new RunControl(); AtomicInteger calls = new AtomicInteger();
        FitnessEvaluator evaluator = (p, s) -> { int call = calls.incrementAndGet(); if (call == 2) control.cancel(); return new FitnessBreakdown(0, 3 - call); };
        var result = new GeneticOptimizer(MONDAY, config(4, 1, 0, 0)).optimize(request(evaluator, 10, Set.of(), control), p -> { });
        assertEquals(2, calls.get()); assertEquals(2, result.evaluationCount()); assertEquals(0, result.completedIterations());
        assertEquals(1, result.bestFitness().softCost()); assertEquals(StoppingPolicy.StopReason.CANCELLED, result.stopReason());
    }
    @Test void expensiveGreedyInitializationUsesSameCancellationAndAccounting() {
        RunControl control = new RunControl(); AtomicInteger calls = new AtomicInteger();
        FitnessEvaluator evaluator = (p, s) -> { if (calls.incrementAndGet() == 2) control.cancel(); return new FitnessBreakdown(0, 0); };
        var c = GeneticTestInputs.config(GeneticConfig.Initialization.GREEDY, GeneticConfig.Selection.TOURNAMENT,
                GeneticConfig.Crossover.UNIFORM, 4, 1, 0, 0, 0);
        var result = new GeneticOptimizer(MONDAY, c).optimize(request(evaluator, 10, Set.of(), control), p -> { });
        assertEquals(2, calls.get()); assertEquals(2, result.evaluationCount()); assertEquals(0, result.completedIterations());
        assertEquals(StoppingPolicy.StopReason.CANCELLED, result.stopReason());
    }
    @Test void localHookGetsTopFractionBoundedQuotaAndSharedEvaluationAccounting() {
        AtomicInteger calls = new AtomicInteger(), hooks = new AtomicInteger();
        List<Double> childScores = new ArrayList<>();
        FitnessEvaluator evaluator = (p, s) -> new FitnessBreakdown(0, 1000 - calls.incrementAndGet());
        LocalImprover hook = (initial, context) -> {
            hooks.incrementAndGet(); childScores.add(initial.fitness().softCost());
            assertEquals(Set.of(1L), context.lockedRequestIds());
            var best = context.evaluate(initial.schedule()).orElseThrow();
            best = context.evaluate(best.schedule()).orElseThrow();
            assertTrue(context.evaluate(best.schedule()).isEmpty()); assertEquals(2, context.evaluationCount());
            return best;
        };
        var result = new GeneticOptimizer(MONDAY, config(5, 1, 0.5, 2), hook)
                .optimize(request(evaluator, 1, Set.of(1L), new RunControl()), p -> { });
        assertEquals(2, hooks.get()); assertEquals(List.of(991.0, 992.0), childScores);
        assertEquals(calls.get(), result.evaluationCount()); assertEquals(13, result.evaluationCount());
        assertEquals(987, result.bestFitness().softCost()); assertEquals(1, result.completedIterations());
    }
    @Test void zeroFractionOrQuotaDoesNotInvokeHook() {
        for (var c : List.of(config(2, 0, 0, 2), config(2, 0, 1, 0))) {
            new GeneticOptimizer(MONDAY, c, (initial, context) -> fail("Hook disabled"))
                    .optimize(request(new DefaultFitnessEvaluator(), 1, Set.of(), new RunControl()), p -> { });
        }
    }
    @Test void rejectsForgedWorseAndLockChangingLocalResults() {
        var c = config(2, 0, 1, 2);
        LocalImprover forged = (initial, context) -> new EvaluatedSchedule(initial.schedule(), new FitnessBreakdown(0, 0.123));
        assertThrows(IllegalArgumentException.class, () -> new GeneticOptimizer(MONDAY, c, forged)
                .optimize(request(new DefaultFitnessEvaluator(), 1, Set.of(1L), new RunControl()), p -> { }));
        AtomicInteger calls = new AtomicInteger();
        LocalImprover worse = (initial, context) -> context.evaluate(initial.schedule()).orElseThrow();
        assertThrows(IllegalArgumentException.class, () -> new GeneticOptimizer(MONDAY, c, worse)
                .optimize(request((p, s) -> new FitnessBreakdown(0, calls.incrementAndGet()), 1, Set.of(1L), new RunControl()), p -> { }));
        LocalImprover movesLock = (initial, context) -> context.evaluate(new MoveDescriptor.MoveAppointment(1, MONDAY.atTime(8, 0))
                .applyTo(initial.schedule(), context.problem(), Set.of())).orElseThrow();
        assertThrows(IllegalArgumentException.class, () -> new GeneticOptimizer(MONDAY, c, movesLock)
                .optimize(request(new DefaultFitnessEvaluator(), 1, Set.of(1L), new RunControl()), p -> { }));
    }
    @Test void fakeClockTimeLimitAndStagnationAreReported() {
        AtomicLong clock = new AtomicLong(); RunControl control = new RunControl(clock::get);
        var original = request((p, s) -> { clock.addAndGet(10); return new FitnessBreakdown(0, 1); }, 10, Set.of(), control);
        var timed = new OptimizationRequest(original.problem(), original.parameters(), original.fitnessEvaluator(), original.initialSchedule(), Set.of(),
                new StoppingPolicy(10, Optional.of(Duration.ofNanos(15)), OptionalInt.empty()), control);
        var result = new GeneticOptimizer(MONDAY, config(4, 1, 0, 0)).optimize(timed, p -> { });
        assertEquals(2, result.evaluationCount()); assertEquals(StoppingPolicy.StopReason.TIME_LIMIT, result.stopReason());
        var flat = request((p, s) -> new FitnessBreakdown(0, 1), 10, Set.of(), new RunControl());
        var stagnant = new OptimizationRequest(flat.problem(), flat.parameters(), flat.fitnessEvaluator(), flat.initialSchedule(), Set.of(),
                new StoppingPolicy(10, Optional.empty(), OptionalInt.of(1)), flat.runControl());
        var stopped = new GeneticOptimizer(MONDAY, config(2, 1, 0, 0)).optimize(stagnant, p -> { });
        assertEquals(1, stopped.completedIterations()); assertEquals(StoppingPolicy.StopReason.STAGNATION_LIMIT, stopped.stopReason());
    }
    @Test void interruptionIsPreserved() {
        Thread.currentThread().interrupt();
        try {
            var result = new GeneticOptimizer(MONDAY).optimize(request(new DefaultFitnessEvaluator(), 10, Set.of(), new RunControl()), p -> { });
            assertEquals(StoppingPolicy.StopReason.INTERRUPTED, result.stopReason()); assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }
    @Test void pauseResumeAndCancelRemainCooperative() throws Exception {
        RunControl control = new RunControl(); control.pause(); AtomicInteger calls = new AtomicInteger();
        CountDownLatch baseline = new CountDownLatch(1);
        var r = request((p, s) -> { calls.incrementAndGet(); baseline.countDown(); return new FitnessBreakdown(0, 0); }, 10, Set.of(), control);
        FutureTask<OptimizationResult> task = new FutureTask<>(() -> new GeneticOptimizer(MONDAY, config(2, 0, 0, 0)).optimize(r, p -> { }));
        Thread worker = new Thread(task); worker.start();
        try {
            assertTrue(baseline.await(2, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (worker.getState() != Thread.State.WAITING && System.nanoTime() < deadline) Thread.onSpinWait();
            assertEquals(Thread.State.WAITING, worker.getState()); assertEquals(1, calls.get()); assertFalse(task.isDone());
            control.resume(); assertEquals(10, task.get(5, TimeUnit.SECONDS).completedIterations());
        } finally { control.cancel(); worker.join(2000); }
    }
    @Test void stoppingInsideGenerationOrLocalHookRetainsScoredBestWithoutCompletingGeneration() {
        for (boolean inHook : List.of(false, true)) {
            RunControl control = new RunControl(); AtomicInteger calls = new AtomicInteger();
            FitnessEvaluator evaluator = (p, schedule) -> {
                int call = calls.incrementAndGet();
                if (!inHook && call == 4) control.cancel();
                return new FitnessBreakdown(0, 100 - call);
            };
            LocalImprover hook = (initial, context) -> {
                var improved = context.evaluate(initial.schedule()).orElseThrow(); control.cancel(); return improved;
            };
            var result = new GeneticOptimizer(MONDAY, config(3, 1, 1, 1), inHook ? hook : null)
                    .optimize(request(evaluator, 10, Set.of(), control), p -> { });
            assertEquals(0, result.completedIterations()); assertEquals(StoppingPolicy.StopReason.CANCELLED, result.stopReason());
            assertEquals(calls.get(), result.evaluationCount()); assertEquals(100 - calls.get(), result.bestFitness().softCost());
        }
    }
    @Test void zeroElitismAndStrongMutationStillRetainInitialGlobalBest() {
        var initial = new AtomicReference<Schedule>(); AtomicInteger worse = new AtomicInteger();
        var r = request((p, schedule) -> {
            boolean original = schedule == initial.get(); if (!original) worse.incrementAndGet();
            return new FitnessBreakdown(0, original ? 0 : 100);
        }, 3, Set.of(), new RunControl());
        initial.set(r.initialSchedule());
        var result = new GeneticOptimizer(MONDAY, config(4, 0, 0, 0)).optimize(r, p -> { });
        assertTrue(worse.get() > 0); assertEquals(0, result.bestFitness().softCost());
        assertSame(r.initialSchedule(), result.bestSchedule()); assertEquals(3, result.completedIterations());
    }

    @Test void elitesSurviveCompletedGenerationsWithStrictlyWorseOffspring() {
        var initial = new AtomicReference<Schedule>(); AtomicInteger worse = new AtomicInteger();
        var r = request((p, schedule) -> {
            boolean original = schedule == initial.get(); if (!original) worse.incrementAndGet();
            return new FitnessBreakdown(0, original ? 0 : 100);
        }, 2, Set.of(), new RunControl()); initial.set(r.initialSchedule());
        var c = new GeneticConfig(2, GeneticConfig.Initialization.RANDOM, GeneticConfig.Selection.TOURNAMENT, 100,
                GeneticConfig.Crossover.UNIFORM, 0, 1, 1, 0, 16, 0, 0);
        var result = new GeneticOptimizer(MONDAY, c).optimize(r, p -> { });
        assertEquals(2, result.completedIterations()); assertEquals(4, result.evaluationCount());
        assertEquals(3, worse.get()); assertSame(r.initialSchedule(), result.bestSchedule());
        assertEquals(0, result.bestFitness().softCost());
    }
    @Test void greedyVariationsAreDeterministicCountedAndAllowDuplicatesWhenFullyLocked() {
        var c = GeneticTestInputs.config(GeneticConfig.Initialization.GREEDY, GeneticConfig.Selection.TOURNAMENT,
                GeneticConfig.Crossover.UNIFORM, 5, 1, 0, 0, 0);
        List<String> first = null;
        for (int run = 0; run < 2; run++) {
            AtomicInteger calls = new AtomicInteger();
            var r = request((p, schedule) -> { calls.incrementAndGet(); return new DefaultFitnessEvaluator().evaluate(p, schedule); }, 10, Set.of(1L), new RunControl());
            var h = harness(r, new Random(42), 100);
            var population = PopulationFactory.create(h.initial(), c, MONDAY, h.context(), r.fitnessEvaluator(), h.tracker());
            var serialized = population.stream().map(e -> CanonicalScheduleSerializer.serialize(e.schedule())).toList();
            if (first == null) first = serialized; else assertEquals(first, serialized);
            assertTrue(new HashSet<>(serialized).size() > 2);
            assertEquals(calls.get(), h.tracker().finish(OptimizationStatus.FEASIBLE, StoppingPolicy.StopReason.COMPLETED).evaluationCount());
        }
        var locked = request(new DefaultFitnessEvaluator(), 10, Set.of(1L, 2L), new RunControl());
        var h = harness(locked, new Random(42), 100);
        var population = PopulationFactory.create(h.initial(), c, MONDAY, h.context(), locked.fitnessEvaluator(), h.tracker());
        assertEquals(5, population.size());
        assertTrue(population.stream().allMatch(e -> e.schedule() == locked.initialSchedule()));
        assertEquals(1, h.tracker().finish(OptimizationStatus.FEASIBLE, StoppingPolicy.StopReason.COMPLETED).evaluationCount());
    }

}
