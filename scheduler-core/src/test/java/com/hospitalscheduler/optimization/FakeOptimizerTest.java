package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.AppointmentRequest;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Patient;
import com.hospitalscheduler.model.Room;
import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.model.TimeSlot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class FakeOptimizerTest {
    private static final FitnessBreakdown BASELINE = new FitnessBreakdown(1, 1);
    private static final FitnessBreakdown IMPROVED = new FitnessBreakdown(0, 50);
    private static final LocalDateTime START = LocalDateTime.of(2026, 11, 23, 9, 0);

    private final AppointmentRequest appointmentRequest = new AppointmentRequest(1, new Patient(1, "Patient"),
            "Cardiology", 15, 1, List.of(), Set.of());
    private final Doctor doctor = new Doctor(1, "Doctor", "Cardiology", List.of(), List.of());
    private final Room room = new Room(1, "Room", Set.of());
    private final OptimizationProblem problem = new OptimizationProblem(List.of(doctor), List.of(room),
            List.of(appointmentRequest));
    private final Schedule initial = schedule(0);
    private final Schedule improved = schedule(1);
    private final Schedule tied = schedule(2);
    private final Schedule worse = schedule(3);

    @Test
    void legacyProgressConstructorRemainsAvailable() {
        var progress = new OptimizationProgress(0, BASELINE);
        assertEquals(0, progress.iteration());
        assertSame(BASELINE, progress.bestFitness());
        assertEquals(1, progress.hardViolations());
        assertTrue(progress.runDetails().isEmpty());
    }

    @Test
    void rejectsIncompleteCandidateBeforeScoringIt() {
        var evaluations = new AtomicInteger();
        var request = request(1, (ignored, candidate) -> {
            evaluations.incrementAndGet();
            return BASELINE;
        });
        Optimizer optimizer = new FakeOptimizer(List.of(List.of(new Schedule(List.of()))));
        assertThrows(IllegalArgumentException.class, () -> optimizer.optimize(request, ignored -> {}));
        assertEquals(1, evaluations.get());
    }

    @Test
    void rejectsChangesToEveryLockedAssignmentFieldBeforeScoring() {
        var otherDoctor = new Doctor(2, "Other", "Cardiology", List.of(), List.of());
        var otherRoom = new Room(2, "Other", Set.of());
        var originalSlot = initial.getAppointments().get(0).getTimeSlot();
        var altered = List.of(
                improved,
                new Schedule(List.of(new Appointment(appointmentRequest, otherDoctor, room, originalSlot))),
                new Schedule(List.of(new Appointment(appointmentRequest, doctor, otherRoom, originalSlot))),
                new Schedule(List.of(new Appointment(appointmentRequest, doctor, room,
                        new com.hospitalscheduler.model.TimeSlot(START, START.plusMinutes(30))))),
                new Schedule(List.of()));
        for (Schedule candidate : altered) {
            var evaluations = new AtomicInteger();
            var request = request(1, (p, s) -> {
                evaluations.incrementAndGet();
                return BASELINE;
            }, policy(1), new RunControl(() -> 0), Set.of(1L));
            var optimizer = new FakeOptimizer(List.of(List.of(candidate)));
            assertThrows(IllegalArgumentException.class, () -> optimizer.optimize(request, ignored -> {}));
            assertEquals(1, evaluations.get());
        }
    }

    @Test
    void acceptsEquivalentLockedAssignmentsAndCarriesDiagnosticsIntoProgressAndResult() {
        var score = new FitnessBreakdown(1, 1, List.of(new FitnessBreakdown.ViolationDetail("test-rule", 1, Set.of(1L))));
        var request = request(1, (p, s) -> score, policy(1), new RunControl(() -> 0), Set.of(1L));
        var updates = new ArrayList<OptimizationProgress>();
        // A separately constructed assignment with equal IDs/times must not count as a lock change.
        var result = new FakeOptimizer(List.of(List.of(schedule(0)))).optimize(request, updates::add);
        assertSame(initial, result.bestSchedule());
        assertEquals(score, result.bestFitness());
        assertTrue(updates.stream().allMatch(progress -> progress.bestFitness().violationDetails().equals(score.violationDetails())));
        assertProgress(updates, List.of(0, 1), List.of(1L, 2L));
        assertResultMatchesProgress(result, updates);
    }

    @Test
    void feasibleInitialBestDeterminesStatusEvenWhenLastCandidateIsInfeasible() {
        var updates = new ArrayList<OptimizationProgress>();
        var result = new FakeOptimizer(List.of(List.of(worse))).optimize(
                request(5, (p, s) -> s == initial ? IMPROVED : BASELINE), updates::add);
        assertSame(initial, result.bestSchedule());
        assertEquals(OptimizationStatus.FEASIBLE, result.status());
        assertEquals(StoppingPolicy.StopReason.COMPLETED, result.stopReason());
        assertResultMatchesProgress(result, updates);
    }

    @Test
    void cancellationBeforeWorkStillPublishesAndReturnsBaseline() {
        var control = new RunControl(() -> 0);
        control.cancel();
        var result = new FakeOptimizer(List.of(List.of(improved))).optimize(
                request(5, (p, s) -> BASELINE, policy(5), control, Set.of()), ignored -> {});
        assertEquals(StoppingPolicy.StopReason.CANCELLED, result.stopReason());
        assertEquals(OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND, result.status());
        assertEquals(1, result.evaluationCount());
        assertSame(initial, result.bestSchedule());
    }

    @Test
    void interruptedCheckpointRetainsBestAndPreservesInterruptFlag() {
        var control = new RunControl(() -> 0);
        control.pause();
        try {
            Thread.currentThread().interrupt();
            var result = new FakeOptimizer(List.of(List.of(improved))).optimize(
                    request(5, (p, s) -> BASELINE, policy(5), control, Set.of()), ignored -> {});
            assertEquals(StoppingPolicy.StopReason.INTERRUPTED, result.stopReason());
            assertTrue(Thread.currentThread().isInterrupted());
            assertSame(initial, result.bestSchedule());
            assertEquals(1, result.evaluationCount());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void interruptionDuringOrdinaryEvaluationRetainsPartialIterationBestAndFlag() {
        var updates = new ArrayList<OptimizationProgress>();
        var evaluated = new ArrayList<Schedule>();
        var request = request(5, (p, candidate) -> {
            evaluated.add(candidate);
            if (candidate == initial) {
                return BASELINE;
            }
            assertSame(improved, candidate);
            Thread.currentThread().interrupt();
            return IMPROVED;
        });
        try {
            var result = new FakeOptimizer(List.of(List.of(improved, worse))).optimize(request, updates::add);
            assertEquals(StoppingPolicy.StopReason.INTERRUPTED, result.stopReason());
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(OptimizationStatus.FEASIBLE, result.status());
            assertSame(improved, result.bestSchedule());
            assertEquals(IMPROVED, result.bestFitness());
            assertEquals(List.of(initial, improved), evaluated);
            assertEquals(List.of(BASELINE, IMPROVED), result.history());
            assertProgress(updates, List.of(0, 0), List.of(1L, 2L));
            assertResultMatchesProgress(result, updates);
        } finally {
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ITERATION_LIMIT", "TIME_LIMIT", "STAGNATION_LIMIT"})
    void reachedLimitStillTakesPrecedenceOverInterruption(String reason) {
        int iterations = reason.equals("ITERATION_LIMIT") ? 0 : 5;
        var policy = new StoppingPolicy(iterations,
                reason.equals("TIME_LIMIT") ? Optional.of(Duration.ZERO) : Optional.empty(),
                reason.equals("STAGNATION_LIMIT") ? OptionalInt.of(0) : OptionalInt.empty());
        var request = request(iterations, (p, s) -> BASELINE, policy, new RunControl(() -> 0), Set.of());
        try {
            Thread.currentThread().interrupt();
            var result = new FakeOptimizer(List.of(List.of(improved))).optimize(request, ignored -> {});
            assertEquals(StoppingPolicy.StopReason.valueOf(reason), result.stopReason());
            assertTrue(Thread.currentThread().isInterrupted());
            assertSame(initial, result.bestSchedule());
            assertEquals(1, result.evaluationCount());
        } finally {
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ITERATION_LIMIT", "TIME_LIMIT", "STAGNATION_LIMIT"})
    void zeroBudgetScoresOnlyTheInitialSchedule(String reason) {
        var evaluated = new ArrayList<Schedule>();
        var updates = new ArrayList<OptimizationProgress>();
        var time = reason.equals("TIME_LIMIT") ? Optional.of(Duration.ZERO) : Optional.<Duration>empty();
        var stagnation = reason.equals("STAGNATION_LIMIT") ? OptionalInt.of(0) : OptionalInt.empty();
        int iterations = reason.equals("ITERATION_LIMIT") ? 0 : 5;
        Optimizer optimizer = new FakeOptimizer(List.of(List.of(improved)));
        var request = request(iterations, (ignored, candidate) -> {
            evaluated.add(candidate);
            return BASELINE;
        }, new StoppingPolicy(iterations, time, stagnation), new RunControl(() -> 0), Set.of());

        OptimizationResult result = optimizer.optimize(request, updates::add);

        assertSame(initial, result.bestSchedule());
        assertEquals(StoppingPolicy.StopReason.valueOf(reason), result.stopReason());
        assertEquals(OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND, result.status());
        assertEquals(0, result.completedIterations());
        assertEquals(1, result.evaluationCount());
        assertEquals(List.of(initial), evaluated);
        assertEquals(List.of(BASELINE), result.history());
        assertProgress(updates, List.of(0), List.of(1L));
        assertSame(initial, details(updates.get(0)).bestSchedule());
    }

    @Test
    void tracksBestAcrossMultiEvaluationIterationsAndKeepsEarlierScheduleOnTies() {
        var scores = Map.of(initial, BASELINE, improved, IMPROVED, tied, IMPROVED, worse, new FitnessBreakdown(1, 0));
        Optimizer optimizer = new FakeOptimizer(List.of(List.of(improved, worse, tied), List.of(worse)));
        var updates = new ArrayList<OptimizationProgress>();

        OptimizationResult result = optimizer.optimize(request(2, (ignored, candidate) -> scores.get(candidate)), updates::add);

        assertEquals(StoppingPolicy.StopReason.ITERATION_LIMIT, result.stopReason());
        assertEquals(OptimizationStatus.FEASIBLE, result.status());
        assertSame(improved, result.bestSchedule());
        assertEquals(IMPROVED, result.bestFitness());
        assertEquals(List.of(BASELINE, IMPROVED, IMPROVED), result.history());
        assertProgress(updates, List.of(0, 1, 2), List.of(1L, 4L, 5L));
        assertEquals(result.history(), updates.stream().map(OptimizationProgress::bestFitness).toList());
        assertSame(initial, details(updates.get(0)).bestSchedule());
        assertSame(improved, details(updates.get(2)).bestSchedule());
        assertResultMatchesProgress(result, updates);
        assertEquals(0, updates.get(2).hardViolations());
        assertThrows(UnsupportedOperationException.class, () -> details(updates.get(0)).bestSchedule()
                .getAppointments().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.bestSchedule().getAppointments().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.history().clear());
    }

    @Test
    void stagnationCountsCompletedIterationsAndResetsOnlyOnImprovement() {
        var updates = new ArrayList<OptimizationProgress>();
        Optimizer optimizer = new FakeOptimizer(
                List.of(List.of(worse, worse, worse), List.of(improved), List.of(tied, tied), List.of(tied), List.of(worse)));
        var request = request(9,
                (ignored, candidate) -> candidate == improved || candidate == tied ? IMPROVED : BASELINE,
                new StoppingPolicy(9, Optional.empty(), OptionalInt.of(2)), new RunControl(() -> 0), Set.of());

        OptimizationResult result = optimizer.optimize(request, updates::add);

        assertEquals(StoppingPolicy.StopReason.STAGNATION_LIMIT, result.stopReason());
        assertSame(improved, result.bestSchedule());
        assertProgress(updates, List.of(0, 1, 2, 3, 4), List.of(1L, 4L, 5L, 7L, 8L));
    }

    @Test
    void cancellationKeepsTheBestFromAnIncompleteIteration() {
        var control = new RunControl(() -> 0);
        var updates = new ArrayList<OptimizationProgress>();
        Optimizer optimizer = new FakeOptimizer(List.of(List.of(improved, worse)));
        var request = request(5, (ignored, candidate) -> {
            if (candidate == initial) {
                return BASELINE;
            }
            assertSame(improved, candidate);
            control.cancel();
            return IMPROVED;
        }, policy(5), control, Set.of());

        OptimizationResult result = optimizer.optimize(request, updates::add);

        assertEquals(StoppingPolicy.StopReason.CANCELLED, result.stopReason());
        assertEquals(OptimizationStatus.FEASIBLE, result.status());
        assertSame(improved, result.bestSchedule());
        assertEquals(List.of(BASELINE, IMPROVED), result.history());
        assertProgress(updates, List.of(0, 0), List.of(1L, 2L));
        assertSame(improved, details(updates.get(1)).bestSchedule());
        assertResultMatchesProgress(result, updates);
    }

    @Test
    void pauseExcludesCheckpointWaitFromActiveBudgetAndResumeAllowsEvaluation() throws Exception {
        var now = new AtomicLong();
        var readsUntilPause = new AtomicInteger();
        var paused = new CountDownLatch(1);
        var control = new RunControl(() -> {
            long reading = now.get();
            if (readsUntilPause.decrementAndGet() == 0) {
                paused.countDown();
            }
            return reading;
        });
        var evaluations = new AtomicInteger();
        var updates = new ArrayList<OptimizationProgress>();
        Optimizer optimizer = new FakeOptimizer(List.of(List.of(improved, worse)));
        var request = request(5, (ignored, candidate) -> {
            evaluations.incrementAndGet();
            if (candidate == initial) {
                return BASELINE;
            }
            assertSame(improved, candidate);
            now.addAndGet(5);
            return IMPROVED;
        }, new StoppingPolicy(5, Optional.of(Duration.ofNanos(5)), OptionalInt.empty()), control, Set.of());
        var worker = Executors.newSingleThreadExecutor();
        try {
            var future = worker.submit(() -> optimizer.optimize(request, progress -> {
                updates.add(progress);
                if (details(progress).evaluationCount() == 1) {
                    control.pause();
                    // The next reads are the pre-checkpoint limit check and entry into the pause.
                    readsUntilPause.set(2);
                }
            }));
            assertTrue(paused.await(5, TimeUnit.SECONDS), "Worker did not reach the paused checkpoint");
            now.addAndGet(100);
            assertEquals(1, evaluations.get());
            assertEquals(Duration.ZERO, control.activeTime());
            control.resume();

            OptimizationResult result = future.get(5, TimeUnit.SECONDS);
            assertEquals(StoppingPolicy.StopReason.TIME_LIMIT, result.stopReason());
            assertSame(improved, result.bestSchedule());
            assertProgress(updates, List.of(0, 0), List.of(1L, 2L));
            assertEquals(Duration.ofNanos(5), details(updates.get(1)).activeElapsed());
            assertEquals(Duration.ofNanos(5), result.activeElapsed());
            assertEquals(Duration.ofNanos(105), result.wallElapsed());
        } finally {
            worker.shutdownNow();
        }
    }

    @Test
    void keepsInitialScheduleWhenNoCandidateImprovesIt() {
        Optimizer optimizer = new FakeOptimizer(List.of(List.of(worse, tied)));

        OptimizationResult result = optimizer.optimize(request(5, (ignored, candidate) ->
                candidate == worse ? new FitnessBreakdown(2, 0) : BASELINE), ignored -> {});

        assertEquals(StoppingPolicy.StopReason.COMPLETED, result.stopReason());
        assertEquals(OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND, result.status());
        assertSame(initial, result.bestSchedule());
        assertEquals(List.of(BASELINE, BASELINE), result.history());
    }

    @Test
    void fixedQuotaRunsUseIndependentControlsAndProduceTheSameCanonicalBest() {
        Optimizer optimizer = new FakeOptimizer(List.of(List.of(improved, tied)));
        FitnessEvaluator evaluator = (ignored, candidate) -> candidate == initial ? BASELINE : IMPROVED;
        var firstRequest = request(1, evaluator);
        var secondRequest = request(1, evaluator);
        var firstUpdates = new ArrayList<OptimizationProgress>();
        var secondUpdates = new ArrayList<OptimizationProgress>();

        OptimizationResult first = optimizer.optimize(firstRequest, firstUpdates::add);
        firstRequest.runControl().cancel();
        OptimizationResult second = optimizer.optimize(secondRequest, secondUpdates::add);

        assertNotSame(firstRequest.runControl(), secondRequest.runControl());
        assertNotEquals(details(firstUpdates.get(0)).runId(), details(secondUpdates.get(0)).runId());
        assertProgress(secondUpdates, List.of(0, 1), List.of(1L, 3L));
        assertEquals(first.bestFitness(), second.bestFitness());
        assertEquals(CanonicalScheduleSerializer.serialize(first.bestSchedule()),
                CanonicalScheduleSerializer.serialize(second.bestSchedule()));
    }

    private static StoppingPolicy policy(int maxIterations) {
        return new StoppingPolicy(maxIterations, Optional.empty(), OptionalInt.empty());
    }

    private OptimizationRequest request(int maxIterations, FitnessEvaluator evaluator) {
        return request(maxIterations, evaluator, policy(maxIterations), new RunControl(() -> 0), Set.of());
    }

    private OptimizationRequest request(int maxIterations, FitnessEvaluator evaluator, StoppingPolicy policy,
                                        RunControl control, Set<Long> locks) {
        return new OptimizationRequest(problem, new OptimizationParameters(42, maxIterations), evaluator,
                initial, locks, policy, control);
    }

    private Schedule schedule(int offsetHours) {
        LocalDateTime start = START.plusHours(offsetHours);
        return new Schedule(List.of(new Appointment(appointmentRequest, doctor, room,
                new TimeSlot(start, start.plusMinutes(15)))));
    }

    private static OptimizationProgress.RunDetails details(OptimizationProgress progress) {
        return progress.runDetails().orElseThrow();
    }

    private static void assertProgress(List<OptimizationProgress> updates, List<Integer> iterations, List<Long> evaluations) {
        assertEquals(iterations, updates.stream().map(OptimizationProgress::iteration).toList());
        assertEquals(evaluations, updates.stream().map(progress -> details(progress).evaluationCount()).toList());
        assertEquals(1, updates.stream().map(progress -> details(progress).runId()).distinct().count());
    }

    private static void assertResultMatchesProgress(OptimizationResult result, List<OptimizationProgress> updates) {
        var last = updates.get(updates.size() - 1);
        assertEquals(last.iteration(), result.completedIterations());
        assertEquals(details(last).evaluationCount(), result.evaluationCount());
        assertSame(details(last).bestSchedule(), result.bestSchedule());
        assertEquals(last.bestFitness(), result.bestFitness());
        assertEquals(updates.stream().map(OptimizationProgress::bestFitness).toList(), result.history());
    }
}
