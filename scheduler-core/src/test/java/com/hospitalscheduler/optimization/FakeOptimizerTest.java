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
import java.util.concurrent.atomic.AtomicReference;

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
    void legacyConstructorsRemainAvailable() {
        var parameters = new OptimizationParameters(42, 1);
        var request = new OptimizationRequest(problem, parameters);
        var progress = new OptimizationProgress(0, BASELINE);

        assertSame(problem, request.problem());
        assertSame(parameters, request.parameters());
        assertTrue(request.initialSchedule().isEmpty());
        assertEquals(0, progress.iteration());
        assertSame(BASELINE, progress.bestFitness());
        assertEquals(1, progress.hardViolations());
        assertTrue(progress.runDetails().isEmpty());
    }

    @Test
    void rejectsMissingOrIncompleteInitialScheduleBeforeScoring() {
        Optimizer optimizer = fake(List.of(), (ignored, candidate) -> fail("Unexpected fitness evaluation"));
        var legacyRequest = new OptimizationRequest(problem, new OptimizationParameters(42, 1));
        var incomplete = new OptimizationRequest(problem, new OptimizationParameters(42, 1), new Schedule(List.of()));

        assertThrows(IllegalArgumentException.class, () -> optimizer.optimize(legacyRequest, ignored -> {}));
        assertThrows(IllegalArgumentException.class, () -> optimizer.optimize(incomplete, ignored -> {}));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ITERATION_LIMIT", "TIME_LIMIT", "STAGNATION_LIMIT"})
    void zeroBudgetScoresOnlyTheInitialSchedule(String reason) {
        var evaluated = new ArrayList<Schedule>();
        var updates = new ArrayList<OptimizationProgress>();
        var time = reason.equals("TIME_LIMIT") ? Optional.of(Duration.ZERO) : Optional.<Duration>empty();
        var stagnation = reason.equals("STAGNATION_LIMIT") ? OptionalInt.of(0) : OptionalInt.empty();
        int iterations = reason.equals("ITERATION_LIMIT") ? 0 : 5;
        Optimizer optimizer = new FakeOptimizer(List.of(List.of(improved)), (ignored, candidate) -> {
            evaluated.add(candidate);
            return BASELINE;
        }, time, stagnation, () -> new RunControl(() -> 0));

        OptimizationResult result = optimizer.optimize(request(iterations), updates::add);

        assertSame(initial, result.bestSchedule());
        assertEquals(reason, result.status());
        assertEquals(List.of(initial), evaluated);
        assertEquals(List.of(BASELINE), result.history());
        assertProgress(updates, List.of(0), List.of(1L));
        assertSame(initial, details(updates.get(0)).bestSchedule());
    }

    @Test
    void tracksBestAcrossMultiEvaluationIterationsAndKeepsEarlierScheduleOnTies() {
        var scores = Map.of(initial, BASELINE, improved, IMPROVED, tied, IMPROVED, worse, new FitnessBreakdown(1, 0));
        Optimizer optimizer = fake(List.of(List.of(improved, worse, tied), List.of(worse)),
                (ignored, candidate) -> scores.get(candidate));
        var updates = new ArrayList<OptimizationProgress>();

        OptimizationResult result = optimizer.optimize(request(2), updates::add);

        assertEquals("ITERATION_LIMIT", result.status());
        assertSame(improved, result.bestSchedule());
        assertEquals(IMPROVED, result.bestFitness());
        assertEquals(List.of(BASELINE, IMPROVED, IMPROVED), result.history());
        assertProgress(updates, List.of(0, 1, 2), List.of(1L, 4L, 5L));
        assertEquals(result.history(), updates.stream().map(OptimizationProgress::bestFitness).toList());
        assertSame(initial, details(updates.get(0)).bestSchedule());
        assertSame(improved, details(updates.get(2)).bestSchedule());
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
                List.of(List.of(worse, worse, worse), List.of(improved), List.of(tied, tied), List.of(tied), List.of(worse)),
                (ignored, candidate) -> candidate == improved || candidate == tied ? IMPROVED : BASELINE,
                Optional.empty(), OptionalInt.of(2), () -> new RunControl(() -> 0));

        OptimizationResult result = optimizer.optimize(request(9), updates::add);

        assertEquals("STAGNATION_LIMIT", result.status());
        assertSame(improved, result.bestSchedule());
        assertProgress(updates, List.of(0, 1, 2, 3, 4), List.of(1L, 4L, 5L, 7L, 8L));
    }

    @Test
    void cancellationKeepsTheBestFromAnIncompleteIteration() {
        var control = new AtomicReference<RunControl>();
        var updates = new ArrayList<OptimizationProgress>();
        Optimizer optimizer = new FakeOptimizer(List.of(List.of(improved, worse)), (ignored, candidate) -> {
            if (candidate == initial) {
                return BASELINE;
            }
            assertSame(improved, candidate);
            control.get().cancel();
            return IMPROVED;
        }, Optional.empty(), OptionalInt.empty(), () -> {
            var fresh = new RunControl(() -> 0);
            control.set(fresh);
            return fresh;
        });

        OptimizationResult result = optimizer.optimize(request(5), updates::add);

        assertEquals("CANCELLED", result.status());
        assertSame(improved, result.bestSchedule());
        assertEquals(List.of(BASELINE, IMPROVED), result.history());
        assertProgress(updates, List.of(0, 0), List.of(1L, 2L));
        assertSame(improved, details(updates.get(1)).bestSchedule());
    }

    @Test
    void pauseExcludesCheckpointWaitFromActiveBudgetAndResumeAllowsEvaluation() throws Exception {
        var now = new AtomicLong();
        var readsUntilPause = new AtomicInteger();
        var paused = new CountDownLatch(1);
        var control = new AtomicReference<RunControl>();
        var evaluations = new AtomicInteger();
        var updates = new ArrayList<OptimizationProgress>();
        Optimizer optimizer = new FakeOptimizer(List.of(List.of(improved, worse)), (ignored, candidate) -> {
            evaluations.incrementAndGet();
            if (candidate == initial) {
                return BASELINE;
            }
            assertSame(improved, candidate);
            now.addAndGet(5);
            return IMPROVED;
        }, Optional.of(Duration.ofNanos(5)), OptionalInt.empty(), () -> {
            var fresh = new RunControl(() -> {
                long reading = now.get();
                if (readsUntilPause.decrementAndGet() == 0) {
                    paused.countDown();
                }
                return reading;
            });
            control.set(fresh);
            return fresh;
        });
        var worker = Executors.newSingleThreadExecutor();
        try {
            var future = worker.submit(() -> optimizer.optimize(request(5), progress -> {
                updates.add(progress);
                if (details(progress).evaluationCount() == 1) {
                    control.get().pause();
                    // The next reads are the pre-checkpoint limit check and entry into the pause.
                    readsUntilPause.set(2);
                }
            }));
            assertTrue(paused.await(5, TimeUnit.SECONDS), "Worker did not reach the paused checkpoint");
            now.addAndGet(100);
            assertEquals(1, evaluations.get());
            assertEquals(Duration.ZERO, control.get().activeTime());
            control.get().resume();

            OptimizationResult result = future.get(5, TimeUnit.SECONDS);
            assertEquals("TIME_LIMIT", result.status());
            assertSame(improved, result.bestSchedule());
            assertProgress(updates, List.of(0, 0), List.of(1L, 2L));
            assertEquals(Duration.ofNanos(5), details(updates.get(1)).activeElapsed());
            assertEquals(Duration.ofNanos(105), control.get().wallTime());
        } finally {
            worker.shutdownNow();
        }
    }

    @Test
    void keepsInitialScheduleWhenNoCandidateImprovesIt() {
        Optimizer optimizer = fake(List.of(List.of(worse, tied)), (ignored, candidate) ->
                candidate == worse ? new FitnessBreakdown(2, 0) : BASELINE);

        OptimizationResult result = optimizer.optimize(request(5), ignored -> {});

        assertEquals("COMPLETED", result.status());
        assertSame(initial, result.bestSchedule());
        assertEquals(List.of(BASELINE, BASELINE), result.history());
    }

    @Test
    void fixedQuotaRunsUseIndependentControlsAndProduceTheSameCanonicalBest() {
        var controls = new ArrayList<RunControl>();
        Optimizer optimizer = new FakeOptimizer(List.of(List.of(improved, tied)),
                (ignored, candidate) -> candidate == initial ? BASELINE : IMPROVED,
                Optional.empty(), OptionalInt.empty(), () -> {
                    var control = new RunControl(() -> 0);
                    controls.add(control);
                    return control;
                });
        var firstUpdates = new ArrayList<OptimizationProgress>();
        var secondUpdates = new ArrayList<OptimizationProgress>();

        OptimizationResult first = optimizer.optimize(request(1), firstUpdates::add);
        controls.get(0).cancel();
        OptimizationResult second = optimizer.optimize(request(1), secondUpdates::add);

        assertEquals(2, controls.size());
        assertNotSame(controls.get(0), controls.get(1));
        assertNotEquals(details(firstUpdates.get(0)).runId(), details(secondUpdates.get(0)).runId());
        assertProgress(secondUpdates, List.of(0, 1), List.of(1L, 3L));
        assertEquals(first.bestFitness(), second.bestFitness());
        assertEquals(CanonicalScheduleSerializer.serialize(first.bestSchedule()),
                CanonicalScheduleSerializer.serialize(second.bestSchedule()));
    }

    private static Optimizer fake(List<List<Schedule>> batches, FitnessEvaluator evaluator) {
        return new FakeOptimizer(batches, evaluator, Optional.empty(), OptionalInt.empty(), () -> new RunControl(() -> 0));
    }

    private OptimizationRequest request(int maxIterations) {
        return new OptimizationRequest(problem, new OptimizationParameters(42, maxIterations), initial);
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
}
