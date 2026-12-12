package com.hospitalscheduler.optimization.greedy;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructorTest.*;
import static org.junit.jupiter.api.Assertions.*;

class GreedyOptimizerTest {
    static OptimizationRequest runRequest(OptimizationProblem problem, Schedule seed, FitnessEvaluator evaluator,
                                          int iterations, RunControl control, Set<Long> locks) {
        return new OptimizationRequest(problem, new OptimizationParameters(42, iterations), evaluator, seed, locks,
                new StoppingPolicy(iterations, Optional.empty(), OptionalInt.empty()), control);
    }

    private static OptimizationRequest withPolicy(OptimizationRequest request, StoppingPolicy policy) {
        return new OptimizationRequest(request.problem(), request.parameters(), request.fitnessEvaluator(),
                request.initialSchedule(), request.lockedRequestIds(), policy, request.runControl());
    }

    private static GreedyOptimizer optimizer() { return new GreedyOptimizer(constructor()); }

    private static Schedule seed(OptimizationProblem problem) {
        return new Schedule(problem.getRequests().stream().map(value -> assignment(problem, value.getId(), 600)).toList());
    }

    @Test
    void improvesPoorSeedAndCountsOnePlacementPerIteration() {
        OptimizationProblem problem = problem(request(1, 5), request(2, 1));
        Schedule initial = seed(problem);
        OptimizationResult result = optimizer().optimize(runRequest(problem, initial, FITNESS, 10, new RunControl(), Set.of()), p -> { });
        assertTrue(result.bestFitness().isBetterThan(FITNESS.evaluate(problem, initial)));
        assertEquals(0, result.bestFitness().hardViolations());
        assertEquals(2, result.completedIterations());
        assertEquals(3, result.evaluationCount());
        assertEquals(StoppingPolicy.StopReason.COMPLETED, result.stopReason());
        assertEquals(OptimizationStatus.FEASIBLE, result.status());
    }

    @Test
    void superiorInitialScheduleIsRetainedEvenWhenConstructionDiffers() {
        OptimizationProblem problem = problem(request(1, 1));
        Schedule initial = seed(problem);
        FitnessEvaluator evaluator = (p, s) -> new FitnessBreakdown(0,
                find(s, 1).getTimeSlot().getStart().equals(slot(600, 630).getStart()) ? 0 : 10);
        OptimizationResult result = optimizer().optimize(runRequest(problem, initial, evaluator, 10, new RunControl(), Set.of()), p -> { });
        assertSame(initial, result.bestSchedule());
        Schedule constructed = constructor().construct(problem, evaluator);
        assertNotEquals(CanonicalScheduleSerializer.serialize(initial), CanonicalScheduleSerializer.serialize(constructed));
        assertEquals(0, result.bestFitness().softCost());
    }

    @Test
    void zeroQuotaEvaluatesAndPublishesOnlyInitialSchedule() {
        OptimizationProblem problem = problem(request(1, 1));
        Schedule initial = seed(problem);
        AtomicInteger calls = new AtomicInteger();
        List<OptimizationProgress> updates = new ArrayList<>();
        OptimizationResult result = optimizer().optimize(runRequest(problem, initial, (p, s) -> {
            calls.incrementAndGet();
            return FITNESS.evaluate(p, s);
        }, 0, new RunControl(), Set.of()), updates::add);
        assertSame(initial, result.bestSchedule());
        assertEquals(1, calls.get());
        assertEquals(1, result.evaluationCount());
        assertEquals(0, result.completedIterations());
        assertEquals(1, updates.size());
        assertEquals(StoppingPolicy.StopReason.ITERATION_LIMIT, result.stopReason());
    }

    @Test
    void partialQuotaStillReturnsCompleteScheduleAndPreservesLocksOnEveryEvaluation() {
        OptimizationProblem problem = problem(request(1, 5), request(2, 1), request(3, 2));
        Schedule initial = new Schedule(List.of(assignment(problem, 1, 600), assignment(problem, 2, 480), assignment(problem, 3, 660)));
        Appointment locked = find(initial, 2);
        AtomicInteger calls = new AtomicInteger();
        FitnessEvaluator evaluator = (p, s) -> {
            calls.incrementAndGet();
            assertTrue(ScheduleCompletenessValidator.isComplete(p, s));
            assertSame(locked, find(s, 2));
            return FITNESS.evaluate(p, s);
        };
        OptimizationResult result = optimizer().optimize(runRequest(problem, initial, evaluator, 1, new RunControl(), Set.of(2L)), p -> { });
        assertEquals(1, result.completedIterations());
        assertEquals(StoppingPolicy.StopReason.ITERATION_LIMIT, result.stopReason());
        assertEquals(calls.get(), result.evaluationCount());
        assertTrue(ScheduleCompletenessValidator.isComplete(problem, result.bestSchedule()));
    }

    @Test
    void fallbackEvaluationsAreBoundedAndKeepSeedAsAnOption() {
        OptimizationProblem problem = problem(request(1, 1, 1, 30, List.of()));
        Schedule initial = seed(problem);
        AtomicInteger calls = new AtomicInteger();
        List<Schedule> evaluated = new ArrayList<>();
        FitnessEvaluator evaluator = (p, s) -> {
            calls.incrementAndGet();
            evaluated.add(s);
            assertTrue(ScheduleCompletenessValidator.isComplete(p, s));
            return new FitnessBreakdown(1, find(s, 1).getTimeSlot().getStart().equals(slot(600, 630).getStart()) ? 0 : 1);
        };
        OptimizationResult result = optimizer().optimize(runRequest(problem, initial, evaluator, 10, new RunControl(), Set.of()), p -> { });
        assertTrue(calls.get() >= 2 && calls.get() <= 4); // baseline plus at most three alternatives
        assertEquals(calls.get(), result.evaluationCount());
        assertSame(initial, result.bestSchedule());
        assertEquals(CanonicalScheduleSerializer.serialize(initial), CanonicalScheduleSerializer.serialize(evaluated.get(1)));
        assertEquals(OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND, result.status());
        assertEquals(StoppingPolicy.StopReason.COMPLETED, result.stopReason());
    }

    @Test
    void fallbackScoresOnlyThreeCompleteAlternativesAndPreservesLocks() {
        List<Room> rooms = new ArrayList<>();
        for (int id = 1; id <= 20; id++) {
            rooms.add(room(id));
        }
        OptimizationProblem problem = new OptimizationProblem(List.of(doctor(1)), rooms,
                List.of(request(1, 5), request(2, 1, 2, 30, List.of(slot(480, 510)))));
        Appointment locked = assignment(problem, 1, 480);
        Schedule initial = new Schedule(List.of(locked, assignment(problem, 2, 600)));
        AtomicInteger count = new AtomicInteger();
        List<String> candidates = new ArrayList<>();
        FitnessEvaluator evaluator = (p, s) -> {
            count.incrementAndGet();
            assertTrue(ScheduleCompletenessValidator.isComplete(p, s));
            assertSame(locked, find(s, 1));
            candidates.add(CanonicalScheduleSerializer.serialize(s));
            return FITNESS.evaluate(p, s);
        };
        OptimizationResult result = optimizer().optimize(runRequest(problem, initial, evaluator, 10,
                new RunControl(), Set.of(1L)), p -> { });
        assertEquals(4, count.get()); // baseline, seed, first individual-compatible slot, week start
        assertEquals(4, result.evaluationCount());
        assertEquals(1, result.completedIterations());
        assertEquals(3, candidates.subList(1, 4).stream().distinct().count());
        assertSame(locked, find(result.bestSchedule(), 1));
        assertFalse(FITNESS.evaluate(problem, initial).isBetterThan(result.bestFitness()));
    }

    @Test
    void emptyAndFullyLockedRunsCompleteWithoutPlacements() {
        OptimizationProblem empty = new OptimizationProblem(List.of(), List.of(), List.of());
        OptimizationResult result = optimizer().optimize(runRequest(empty, new Schedule(List.of()), FITNESS, 5, new RunControl(), Set.of()), p -> { });
        assertEquals(0, result.completedIterations());
        assertEquals(1, result.evaluationCount());
        assertEquals(StoppingPolicy.StopReason.COMPLETED, result.stopReason());
        OptimizationProblem problem = problem(request(1, 1));
        Schedule initial = seed(problem);
        OptimizationResult locked = optimizer().optimize(runRequest(problem, initial, FITNESS, 5, new RunControl(), Set.of(1L)), p -> { });
        assertSame(initial, locked.bestSchedule());
        assertEquals(0, locked.completedIterations());
        assertEquals(1, locked.evaluationCount());
    }

    @Test
    void cancellationBeforeExecutionRetainsBaseline() {
        OptimizationProblem problem = problem(request(1, 1));
        Schedule initial = seed(problem);
        RunControl control = new RunControl();
        control.cancel();
        OptimizationResult result = optimizer().optimize(runRequest(problem, initial, FITNESS, 10, control, Set.of()), p -> { });
        assertSame(initial, result.bestSchedule());
        assertEquals(1, result.evaluationCount());
        assertEquals(StoppingPolicy.StopReason.CANCELLED, result.stopReason());
    }

    @Test
    void cancellationAfterEvaluationPublishesPartialIterationAndRetainsImprovement() {
        OptimizationProblem problem = problem(request(1, 1));
        RunControl control = new RunControl();
        AtomicInteger calls = new AtomicInteger();
        List<OptimizationProgress> updates = new ArrayList<>();
        OptimizationResult result = optimizer().optimize(runRequest(problem, seed(problem), (p, s) -> {
            if (calls.incrementAndGet() == 2) {
                control.cancel();
            }
            return FITNESS.evaluate(p, s);
        }, 10, control, Set.of()), updates::add);
        assertEquals(StoppingPolicy.StopReason.CANCELLED, result.stopReason());
        assertEquals(0, result.completedIterations());
        assertEquals(2, result.evaluationCount());
        assertEquals(2, updates.size());
        assertEquals(0, updates.get(1).iteration());
        assertEquals(2, updates.get(1).runDetails().orElseThrow().evaluationCount());
        assertEquals(slot(480, 510).getStart(), find(result.bestSchedule(), 1).getTimeSlot().getStart());
        assertEquals(result.bestFitness(), result.history().get(1));
    }

    @Test
    void cancellationInsideFallbackSearchDoesNotWaitForAnEvaluation() {
        OptimizationProblem problem = problem(request(1, 1, 1, 30, List.of()));
        AtomicReference<RunControl> reference = new AtomicReference<>();
        AtomicInteger checkpoints = new AtomicInteger();
        RunControl control = new RunControl(() -> {
            if (checkpoints.incrementAndGet() == 100) {
                reference.get().cancel();
            }
            return 0;
        });
        reference.set(control);
        OptimizationResult result = optimizer().optimize(runRequest(problem, seed(problem), FITNESS, 10, control, Set.of()), p -> { });
        assertEquals(StoppingPolicy.StopReason.CANCELLED, result.stopReason());
        assertEquals(1, result.evaluationCount());
        assertEquals(0, result.completedIterations());
        assertTrue(checkpoints.get() < 150);
    }

    @Test
    void timeLimitInsideCandidateSearchUsesInjectableClock() {
        OptimizationProblem problem = problem(request(1, 1, 1, 30, List.of()));
        AtomicLong clock = new AtomicLong();
        RunControl control = new RunControl(clock::getAndIncrement);
        OptimizationRequest request = withPolicy(runRequest(problem, seed(problem), FITNESS, 10, control, Set.of()),
                new StoppingPolicy(10, Optional.of(Duration.ofNanos(100)), OptionalInt.empty()));
        OptimizationResult result = optimizer().optimize(request, p -> { });
        assertEquals(StoppingPolicy.StopReason.TIME_LIMIT, result.stopReason());
        assertEquals(1, result.evaluationCount());
        assertEquals(0, result.completedIterations());
        assertTrue(ScheduleCompletenessValidator.isComplete(problem, result.bestSchedule()));
    }

    @Test
    void elapsedTimeAfterEvaluationRetainsCandidateAndPartialProgress() {
        OptimizationProblem problem = problem(request(1, 1));
        AtomicLong clock = new AtomicLong();
        AtomicInteger calls = new AtomicInteger();
        RunControl control = new RunControl(clock::get);
        FitnessEvaluator evaluator = (p, s) -> {
            if (calls.incrementAndGet() == 2) {
                clock.set(100);
            }
            return FITNESS.evaluate(p, s);
        };
        OptimizationRequest request = withPolicy(runRequest(problem, seed(problem), evaluator, 10, control, Set.of()),
                new StoppingPolicy(10, Optional.of(Duration.ofNanos(100)), OptionalInt.empty()));
        OptimizationResult result = optimizer().optimize(request, p -> { });
        assertEquals(StoppingPolicy.StopReason.TIME_LIMIT, result.stopReason());
        assertEquals(0, result.completedIterations());
        assertEquals(2, result.evaluationCount());
        assertEquals(2, result.history().size());
        assertEquals(Duration.ofNanos(100), result.activeElapsed());
    }

    @Test
    void stagnationStopsAfterCompletedNonImprovingPlacement() {
        OptimizationProblem problem = problem(request(1, 1), request(2, 1));
        FitnessEvaluator constant = (p, s) -> new FitnessBreakdown(0, 0);
        OptimizationRequest request = withPolicy(runRequest(problem, seed(problem), constant, 10, new RunControl(), Set.of()),
                new StoppingPolicy(10, Optional.empty(), OptionalInt.of(1)));
        OptimizationResult result = optimizer().optimize(request, p -> { });
        assertEquals(StoppingPolicy.StopReason.STAGNATION_LIMIT, result.stopReason());
        assertEquals(1, result.completedIterations());
        assertEquals(2, result.evaluationCount());
    }

    @Test
    void timeLimitPrecedesZeroIterationLimitAndCancellation() {
        OptimizationProblem problem = problem(request(1, 1));
        RunControl control = new RunControl(() -> 0);
        control.cancel();
        OptimizationRequest request = withPolicy(runRequest(problem, seed(problem), FITNESS, 0, control, Set.of()),
                new StoppingPolicy(0, Optional.of(Duration.ZERO), OptionalInt.of(0)));
        assertEquals(StoppingPolicy.StopReason.TIME_LIMIT, optimizer().optimize(request, p -> { }).stopReason());
    }

    @Test
    void historyAndProgressMatchActualEvaluatorInvocations() {
        OptimizationProblem problem = problem(request(1, 5), request(2, 2), request(3, 1));
        AtomicInteger evaluations = new AtomicInteger();
        List<OptimizationProgress> updates = new ArrayList<>();
        OptimizationResult result = optimizer().optimize(runRequest(problem, seed(problem), (p, s) -> {
            evaluations.incrementAndGet();
            assertTrue(ScheduleCompletenessValidator.isComplete(p, s));
            return FITNESS.evaluate(p, s);
        }, 10, new RunControl(), Set.of()), updates::add);
        assertEquals(evaluations.get(), result.evaluationCount());
        assertEquals(result.history().size(), updates.size());
        for (int index = 0; index < updates.size(); index++) {
            OptimizationProgress update = updates.get(index);
            assertEquals(index, update.iteration());
            assertEquals(index + 1, update.runDetails().orElseThrow().evaluationCount());
            assertEquals(FITNESS.evaluate(problem, update.runDetails().orElseThrow().bestSchedule()), update.bestFitness());
            if (index > 0) {
                assertFalse(updates.get(index - 1).bestFitness().isBetterThan(update.bestFitness()));
            }
        }
        assertEquals(result.bestFitness(), result.history().get(result.history().size() - 1));
        assertThrows(UnsupportedOperationException.class, () -> result.history().clear());
    }

    @Test
    void ordinaryThreadInterruptionPreservesFlagAndPartialBest() throws Exception {
        OptimizationProblem problem = problem(request(1, 1));
        AtomicInteger calls = new AtomicInteger();
        OptimizationRequest request = runRequest(problem, seed(problem), (p, s) -> {
            if (calls.incrementAndGet() == 2) {
                Thread.currentThread().interrupt();
            }
            return FITNESS.evaluate(p, s);
        }, 10, new RunControl(), Set.of());
        try (Worker worker = new Worker(request, p -> { }, false)) {
            OptimizationResult result = worker.result();
            assertEquals(StoppingPolicy.StopReason.INTERRUPTED, result.stopReason());
            assertTrue(worker.interrupted.get());
            assertEquals(0, result.completedIterations());
            assertEquals(2, result.evaluationCount());
            assertEquals(slot(480, 510).getStart(), find(result.bestSchedule(), 1).getTimeSlot().getStart());
        }
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    void interruptionBeforeConstructionIsDetectedAndFlagPreserved() throws Exception {
        OptimizationProblem problem = problem(request(1, 1));
        try (Worker worker = new Worker(runRequest(problem, seed(problem), FITNESS, 10, new RunControl(), Set.of()), p -> { }, true)) {
            assertEquals(StoppingPolicy.StopReason.INTERRUPTED, worker.result().stopReason());
            assertTrue(worker.interrupted.get());
            assertEquals(1, worker.result().evaluationCount());
        }
    }

    @Test
    void pauseResumeExcludesPausedTimeAndCompletes() throws Exception {
        AtomicLong clock = new AtomicLong();
        RunControl control = new RunControl(clock::get);
        control.pause();
        OptimizationProblem problem = problem(request(1, 1));
        CountDownLatch published = new CountDownLatch(1);
        try (Worker worker = new Worker(runRequest(problem, seed(problem), FITNESS, 10, control, Set.of()), p -> published.countDown(), false)) {
            assertTrue(published.await(5, TimeUnit.SECONDS));
            worker.awaitPause();
            clock.set(1_000_000);
            assertEquals(Duration.ZERO, control.activeTime());
            control.resume();
            OptimizationResult result = worker.result();
            assertEquals(StoppingPolicy.StopReason.COMPLETED, result.stopReason());
            assertEquals(Duration.ZERO, result.activeElapsed());
            assertEquals(Duration.ofNanos(1_000_000), result.wallElapsed());
        }
    }

    @Test
    void cancellationWhilePausedUnblocksWorker() throws Exception {
        RunControl control = new RunControl();
        control.pause();
        OptimizationProblem problem = problem(request(1, 1));
        try (Worker worker = new Worker(runRequest(problem, seed(problem), FITNESS, 10, control, Set.of()), p -> { }, false)) {
            worker.awaitPause();
            control.cancel();
            assertEquals(StoppingPolicy.StopReason.CANCELLED, worker.result().stopReason());
            assertEquals(1, worker.result().evaluationCount());
        }
    }

    @Test
    void interruptionWhilePausedUnblocksWorkerAndRestoresFlag() throws Exception {
        RunControl control = new RunControl();
        control.pause();
        OptimizationProblem problem = problem(request(1, 1));
        try (Worker worker = new Worker(runRequest(problem, seed(problem), FITNESS, 10, control, Set.of()), p -> { }, false)) {
            worker.awaitPause();
            worker.thread.interrupt();
            assertEquals(StoppingPolicy.StopReason.INTERRUPTED, worker.result().stopReason());
            assertTrue(worker.interrupted.get());
            assertEquals(1, worker.result().evaluationCount());
        }
    }

    private static final class Worker implements AutoCloseable {
        private final AtomicReference<OptimizationResult> result = new AtomicReference<>();
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final AtomicBoolean interrupted = new AtomicBoolean();
        private final Thread thread;

        private Worker(OptimizationRequest request, ProgressListener listener, boolean interruptAtStart) {
            thread = new Thread(() -> {
                try {
                    if (interruptAtStart) {
                        Thread.currentThread().interrupt();
                    }
                    result.set(optimizer().optimize(request, listener));
                    interrupted.set(Thread.currentThread().isInterrupted());
                } catch (Throwable exception) {
                    failure.set(exception);
                }
            }, "greedy-test-worker");
            thread.start();
        }

        private void awaitPause() throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (thread.getState() != Thread.State.WAITING && thread.isAlive() && System.nanoTime() < deadline) {
                Thread.sleep(1);
            }
            assertEquals(Thread.State.WAITING, thread.getState());
        }

        private OptimizationResult result() throws InterruptedException {
            thread.join(5000);
            assertFalse(thread.isAlive(), "Worker must terminate");
            if (failure.get() != null) {
                throw new AssertionError("Worker failed", failure.get());
            }
            assertNotNull(result.get());
            return result.get();
        }

        @Override
        public void close() throws InterruptedException {
            thread.interrupt();
            thread.join(5000);
            assertFalse(thread.isAlive(), "Worker must be cleaned up");
        }
    }
}
