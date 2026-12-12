package com.hospitalscheduler.optimization.branchandbound;

import com.hospitalscheduler.optimization.*;

import com.hospitalscheduler.model.*;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class BranchAndBoundOptimizerTest {
    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 30);
    private final BranchAndBoundOptimizer optimizer = new BranchAndBoundOptimizer(MONDAY);

    @Test
    void improvesTheSuppliedIncumbentAndMatchesTheIndependentOracle() {
        OptimizationProblem problem = problem(2, 30);
        Schedule initial = reversedSchedule(problem);
        DefaultFitnessEvaluator evaluator = new DefaultFitnessEvaluator();
        List<OptimizationProgress> progress = new ArrayList<>();
        OptimizationResult result = optimizer.optimize(request(problem, initial, evaluator, 1000, Set.of()),
                evaluator.evaluate(problem, initial), progress::add);

        assertEquals(OptimizationStatus.OPTIMAL, result.status());
        assertEquals(StoppingPolicy.StopReason.EXHAUSTIVE_SEARCH, result.stopReason());
        assertEquals(2.0, result.bestFitness().softCost());
        assertEquals(ExhaustiveSolver.solve(problem, evaluator, MONDAY).orElseThrow().fitness(), result.bestFitness());
        assertTrue(ScheduleCompletenessValidator.isComplete(problem, result.bestSchedule()));
        assertEquals(0, result.bestFitness().hardViolations());
        assertEquals(result.bestFitness(), evaluator.evaluate(problem, result.bestSchedule()));
        assertFalse(progress.isEmpty());
        for (int i = 1; i < result.history().size(); i++) {
            assertFalse(result.history().get(i - 1).isBetterThan(result.history().get(i)));
        }
        assertEquals(result.bestFitness(), result.history().get(result.history().size() - 1));
        assertEquals(6.0, evaluator.evaluate(problem, initial).softCost());
    }

    @Test
    void usesCachedFitnessAndPrunesWithoutEvaluatingPartialSchedules() {
        OptimizationProblem problem = problem(2, 30);
        Schedule initial = reversedSchedule(problem);
        FitnessBreakdown cached = new DefaultFitnessEvaluator().evaluate(problem, initial);
        int[] evaluations = {0};
        DefaultFitnessEvaluator evaluator = new DefaultFitnessEvaluator() {
            @Override
            public FitnessBreakdown evaluate(OptimizationProblem p, Schedule schedule) {
                evaluations[0]++;
                assertTrue(ScheduleCompletenessValidator.isComplete(p, schedule));
                assertEquals(0, super.evaluate(p, schedule).hardViolations());
                return super.evaluate(p, schedule);
            }
        };
        OptimizationResult result = optimizer.optimize(request(problem, initial, evaluator, 1000, Set.of()),
                cached, progress -> { });

        // Only the improved leaf is scored. The worse feasible branch is cut by its waiting bound.
        assertEquals(1, evaluations[0]);
        assertEquals(2, result.evaluationCount());
        assertEquals(2.0, result.bestFitness().softCost());
    }

    @Test
    void matchesTheOracleForTwoThreeAndFourRequestsWithDifferentWeights() {
        for (int count = 2; count <= 4; count++) {
            OptimizationProblem problem = problem(count, 15);
            for (DefaultFitnessEvaluator evaluator : List.of(new DefaultFitnessEvaluator(),
                    new DefaultFitnessEvaluator(0.25, 3, 2), new DefaultFitnessEvaluator(0, 2, 0))) {
                OptimizationResult result = optimizer.optimize(request(problem, reversedSchedule(problem),
                        evaluator, 10000, Set.of()), progress -> { });
                assertEquals(OptimizationStatus.OPTIMAL, result.status());
                assertEquals(ExhaustiveSolver.solve(problem, evaluator, MONDAY).orElseThrow().fitness(),
                        result.bestFitness());
            }
        }
    }

    @Test
    void findsAFeasibleScheduleEvenWhenTheInitialScheduleHasHardViolationsAndZeroSoftCost() {
        OptimizationProblem problem = problem(2, 30);
        Schedule initial = overlappingSchedule(problem);
        OptimizationResult result = optimizer.optimize(request(problem, initial,
                new DefaultFitnessEvaluator(), 1000, Set.of()), progress -> { });
        assertEquals(OptimizationStatus.OPTIMAL, result.status());
        assertEquals(0, result.bestFitness().hardViolations());
        assertEquals(2.0, result.bestFitness().softCost());
    }

    @Test
    void certifiesInfeasibilityOnlyAfterSearchingAndNeverReturnsAPartialSchedule() {
        OptimizationProblem problem = problem(3, 30);
        OptimizationResult result = optimizer.optimize(request(problem, overlappingSchedule(problem),
                new DefaultFitnessEvaluator(), 1000, Set.of()), progress -> { });
        assertEquals(OptimizationStatus.INFEASIBLE, result.status());
        assertEquals(StoppingPolicy.StopReason.EXHAUSTIVE_SEARCH, result.stopReason());
        assertTrue(ScheduleCompletenessValidator.isComplete(problem, result.bestSchedule()));
        assertTrue(ExhaustiveSolver.solve(problem, new DefaultFitnessEvaluator(), MONDAY).isEmpty());
    }

    @Test
    void optimizesAroundALaterLockedRequestEvenWhenMovingItWouldImproveTheScore() {
        OptimizationProblem problem = problem(2, 30);
        Schedule initial = overlappingSchedule(problem);
        var evaluator = new DefaultFitnessEvaluator();
        OptimizationResult result = optimizer.optimize(request(problem, initial, evaluator, 1000, Set.of(2L)),
                evaluator.evaluate(problem, initial), progress -> { });

        assertEquals(OptimizationStatus.OPTIMAL, result.status());
        assertEquals(0, result.bestFitness().hardViolations());
        assertEquals(6.0, result.bestFitness().softCost());
        assertEquals(MONDAY.atTime(9, 30), result.bestSchedule().getAppointments().get(0).getTimeSlot().getStart());
        assertEquals(MONDAY.atTime(9, 0), result.bestSchedule().getAppointments().get(1).getTimeSlot().getStart());
    }

    @Test
    void conflictingLocksLeaveNoFeasibleSchedule() {
        OptimizationProblem problem = problem(2, 30);
        Schedule initial = overlappingSchedule(problem);
        OptimizationResult result = optimizer.optimize(request(problem, initial, new DefaultFitnessEvaluator(),
                1000, Set.of(1L, 2L)), progress -> { });

        assertEquals(OptimizationStatus.INFEASIBLE, result.status());
        assertSame(initial, result.bestSchedule());
    }

    @Test
    void individuallyUnavailableLockCannotBeMovedToAValidSlot() {
        OptimizationProblem problem = problem(1, 30);
        Schedule initial = new Schedule(List.of(assignment(problem, 0, slot(8, 30, 9, 0))));
        OptimizationResult result = optimizer.optimize(request(problem, initial, new DefaultFitnessEvaluator(),
                1000, Set.of(1L)), progress -> { });

        assertEquals(OptimizationStatus.INFEASIBLE, result.status());
        assertSame(initial, result.bestSchedule());
    }

    @Test
    void startingAssignmentsDoNotRestrictTheSearchDomains() {
        OptimizationProblem problem = problem(2, 30);
        Schedule initial = reversedSchedule(problem);
        OptimizationResult result = optimizer.optimize(request(problem, initial,
                new DefaultFitnessEvaluator(), 1000, Set.of()), progress -> { });
        assertEquals(MONDAY.atTime(9, 30), initial.getAppointments().get(0).getTimeSlot().getStart());
        assertEquals(MONDAY.atTime(9, 0), result.bestSchedule().getAppointments().get(0).getTimeSlot().getStart());
        assertEquals(ExhaustiveSolver.solve(problem, new DefaultFitnessEvaluator(), MONDAY).orElseThrow().fitness(),
                result.bestFitness());
    }

    @Test
    void zeroAndShortBudgetsKeepTheIncumbentWithoutClaimingOptimality() {
        OptimizationProblem problem = problem(2, 30);
        Schedule initial = reversedSchedule(problem);
        for (int quota : List.of(0, 1)) {
            OptimizationResult result = optimizer.optimize(request(problem, initial,
                    new DefaultFitnessEvaluator(), quota, Set.of()), progress -> { });
            assertEquals(OptimizationStatus.FEASIBLE, result.status());
            assertEquals(StoppingPolicy.StopReason.ITERATION_LIMIT, result.stopReason());
            assertSame(initial, result.bestSchedule());
            assertTrue(result.completedIterations() <= quota);
        }
    }

    @Test
    void checksCancellationAndAnInjectedDeadline() {
        OptimizationProblem problem = problem(2, 30);
        Schedule initial = reversedSchedule(problem);
        OptimizationRequest cancelled = request(problem, initial, new DefaultFitnessEvaluator(), 1000, Set.of());
        cancelled.runControl().cancel();
        assertEquals(StoppingPolicy.StopReason.CANCELLED,
                optimizer.optimize(cancelled, progress -> { }).stopReason());

        AtomicLong clock = new AtomicLong();
        RunControl control = new RunControl(clock::get);
        OptimizationRequest timed = new OptimizationRequest(problem, new OptimizationParameters(1, 1000),
                new DefaultFitnessEvaluator(), initial, Set.of(),
                new StoppingPolicy(1000, Optional.of(Duration.ofNanos(10)), OptionalInt.empty()), control);
        OptimizationResult result = optimizer.optimize(timed, progress -> clock.addAndGet(10));
        assertEquals(StoppingPolicy.StopReason.TIME_LIMIT, result.stopReason());
        assertEquals(OptimizationStatus.FEASIBLE, result.status());
    }

    @Test
    void repeatedRunsProduceTheSameScheduleAndFitness() {
        OptimizationProblem problem = problem(3, 15);
        Schedule initial = reversedSchedule(problem);
        OptimizationResult first = optimizer.optimize(request(problem, initial,
                new DefaultFitnessEvaluator(), 1000, Set.of()), progress -> { });
        OptimizationResult second = optimizer.optimize(request(problem, initial,
                new DefaultFitnessEvaluator(), 1000, Set.of()), progress -> { });
        assertEquals(first.bestFitness(), second.bestFitness());
        assertEquals(first.history(), second.history());
        assertEquals(CanonicalScheduleSerializer.serialize(first.bestSchedule()),
                CanonicalScheduleSerializer.serialize(second.bestSchedule()));
    }

    @Test
    void genericEvaluatorsUseZeroBoundInsteadOfAssumingTheWaitingFormula() {
        OptimizationProblem problem = problem(2, 30);
        FitnessEvaluator evaluator = (p, schedule) -> {
            FitnessBreakdown standard = new DefaultFitnessEvaluator().evaluate(p, schedule);
            double cost = schedule.getAppointments().get(0).getTimeSlot().getStart().equals(MONDAY.atTime(9, 0)) ? 100 : 0;
            return new FitnessBreakdown(standard.hardViolations(), cost);
        };
        OptimizationResult result = optimizer.optimize(request(problem, reversedSchedule(problem), evaluator,
                1000, Set.of()), progress -> { });
        assertEquals(OptimizationStatus.OPTIMAL, result.status());
        assertEquals(0, result.bestFitness().softCost());
    }

    @Test
    void doesNotPruneAPartialScheduleWhoseGapCanBeFilled() {
        Doctor doctor = new Doctor(1, "Doctor", "Cardiology", List.of(slot(9, 0, 11, 0)), List.of());
        Room room = new Room(1, "Room", Set.of());
        AppointmentRequest a = new AppointmentRequest(1, new Patient(1, "A"), "Cardiology", 30, 1,
                List.of(slot(9, 0, 9, 30)), Set.of());
        AppointmentRequest b = new AppointmentRequest(2, new Patient(2, "B"), "Cardiology", 30, 0,
                List.of(slot(9, 30, 10, 30)), Set.of());
        AppointmentRequest c = new AppointmentRequest(3, new Patient(3, "C"), "Cardiology", 30, 1,
                List.of(slot(9, 15, 11, 0)), Set.of());
        OptimizationProblem problem = new OptimizationProblem(List.of(doctor), List.of(room), List.of(a, b, c));
        Schedule initial = new Schedule(List.of(assignment(problem, 0, slot(9, 0, 9, 30)),
                assignment(problem, 1, slot(9, 30, 10, 0)), assignment(problem, 2, slot(10, 0, 10, 30))));
        DefaultFitnessEvaluator evaluator = new DefaultFitnessEvaluator(1, 10, 1);
        Schedule partial = new Schedule(List.of(assignment(problem, 0, slot(9, 0, 9, 30)),
                assignment(problem, 1, slot(10, 0, 10, 30))));
        OptimizationResult result = optimizer.optimize(request(problem, initial, evaluator, 1000, Set.of()), progress -> { });

        assertEquals(20, evaluator.evaluate(problem, partial).softCost());
        assertEquals(3, evaluator.evaluate(problem, initial).softCost());
        assertEquals(0, evaluator.waitingCostLowerBound(partial));
        assertEquals(1, result.bestFitness().softCost());
        assertEquals(ExhaustiveSolver.solve(problem, evaluator, MONDAY).orElseThrow().fitness(), result.bestFitness());
    }

    @Test
    void avoidsRoomOnlyAndPatientOnlyCollisions() {
        for (boolean sharedPatient : List.of(false, true)) {
            Doctor a = new Doctor(1, "A", "A", List.of(slot(9, 0, 10, 0)), List.of());
            Doctor b = new Doctor(2, "B", "B", List.of(slot(9, 0, 10, 0)), List.of());
            Room first = new Room(1, "First", Set.of("X"));
            Room second = sharedPatient ? new Room(2, "Second", Set.of("Y")) : first;
            Patient patient = new Patient(1, "First");
            AppointmentRequest r1 = new AppointmentRequest(1, patient, "A", 30, 1,
                    List.of(slot(9, 0, 10, 0)), Set.of("X"));
            AppointmentRequest r2 = new AppointmentRequest(2, sharedPatient ? patient : new Patient(2, "Second"),
                    "B", 30, 1, List.of(slot(9, 0, 10, 0)), sharedPatient ? Set.of("Y") : Set.of("X"));
            OptimizationProblem problem = new OptimizationProblem(List.of(a, b),
                    sharedPatient ? List.of(first, second) : List.of(first), List.of(r1, r2));
            Schedule initial = new Schedule(List.of(new Appointment(r1, a, first, slot(9, 0, 9, 30)),
                    new Appointment(r2, b, second, slot(9, 0, 9, 30))));
            OptimizationResult result = optimizer.optimize(request(problem, initial,
                    new DefaultFitnessEvaluator(), 1000, Set.of()), progress -> { });
            assertEquals(OptimizationStatus.OPTIMAL, result.status());
            assertEquals(0, result.bestFitness().hardViolations());
            assertFalse(result.bestSchedule().getAppointments().get(0).getTimeSlot()
                    .overlaps(result.bestSchedule().getAppointments().get(1).getTimeSlot()));
        }
    }

    @Test
    void handlesEmptyProblemsAndRequestsWithEmptyDomains() {
        OptimizationProblem empty = new OptimizationProblem(List.of(), List.of(), List.of());
        OptimizationResult result = optimizer.optimize(request(empty, new Schedule(List.of()),
                new DefaultFitnessEvaluator(), 1000, Set.of()), progress -> { });
        assertEquals(OptimizationStatus.OPTIMAL, result.status());
        assertTrue(result.bestSchedule().getAppointments().isEmpty());

        OptimizationProblem base = problem(2, 30);
        Doctor absent = new Doctor(1, "Doctor", "Cardiology", List.of(), List.of());
        OptimizationProblem impossible = new OptimizationProblem(List.of(absent), base.getRooms(), base.getRequests());
        OptimizationResult infeasible = optimizer.optimize(request(impossible, overlappingSchedule(impossible),
                new DefaultFitnessEvaluator(), 1000, Set.of()), progress -> { });
        assertEquals(OptimizationStatus.INFEASIBLE, infeasible.status());
        assertTrue(ScheduleCompletenessValidator.isComplete(impossible, infeasible.bestSchedule()));
    }

    @Test
    void honorsStagnationInterruptionAndCancellationInsideTheSearch() {
        OptimizationProblem problem = problem(2, 30);
        Schedule initial = reversedSchedule(problem);
        OptimizationRequest stagnant = new OptimizationRequest(problem, new OptimizationParameters(1, 1000),
                new DefaultFitnessEvaluator(), initial, Set.of(),
                new StoppingPolicy(1000, Optional.empty(), OptionalInt.of(1)), new RunControl());
        assertEquals(StoppingPolicy.StopReason.STAGNATION_LIMIT,
                optimizer.optimize(stagnant, progress -> { }).stopReason());

        try {
            Thread.currentThread().interrupt();
            assertEquals(StoppingPolicy.StopReason.INTERRUPTED,
                    optimizer.optimize(request(problem, initial, new DefaultFitnessEvaluator(), 1000, Set.of()),
                            progress -> { }).stopReason());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }

        OptimizationRequest cancelled = request(problem, initial, new DefaultFitnessEvaluator(), 1000, Set.of());
        OptimizationResult result = optimizer.optimize(cancelled, progress -> {
            if (progress.iteration() == 2) cancelled.runControl().cancel();
        });
        assertEquals(StoppingPolicy.StopReason.CANCELLED, result.stopReason());
        assertEquals(OptimizationStatus.FEASIBLE, result.status());
        assertEquals(2, result.completedIterations());
    }

    @Test
    void resumesAPausedRun() throws Exception {
        OptimizationProblem problem = problem(2, 30);
        OptimizationRequest request = request(problem, reversedSchedule(problem), new DefaultFitnessEvaluator(), 1000, Set.of());
        request.runControl().pause();
        CountDownLatch started = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var future = executor.submit(() -> optimizer.optimize(request, progress -> started.countDown()));
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertFalse(future.isDone());
            request.runControl().resume();
            assertEquals(OptimizationStatus.OPTIMAL, future.get(2, TimeUnit.SECONDS).status());
        } finally {
            request.runControl().cancel();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));
        }
    }

    private static OptimizationRequest request(OptimizationProblem problem, Schedule initial, FitnessEvaluator evaluator,
                                               int iterations, Set<Long> locks) {
        return new OptimizationRequest(problem, new OptimizationParameters(42, iterations), evaluator, initial, locks,
                new StoppingPolicy(iterations, Optional.empty(), OptionalInt.empty()), new RunControl());
    }

    private static OptimizationProblem problem(int count, int duration) {
        Doctor doctor = new Doctor(1, "Doctor", "Cardiology", List.of(slot(9, 0, 10, 0)), List.of());
        Room room = new Room(1, "Room", Set.of());
        List<AppointmentRequest> requests = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            requests.add(new AppointmentRequest(i + 1, new Patient(i + 1, "Patient " + i), "Cardiology",
                    duration, i == 0 ? 3 : 1, List.of(slot(9, 0, 10, 0)), Set.of()));
        }
        return new OptimizationProblem(List.of(doctor), List.of(room), requests);
    }

    private static Schedule reversedSchedule(OptimizationProblem problem) {
        List<Appointment> appointments = new ArrayList<>();
        for (int i = 0; i < problem.getRequests().size(); i++) {
            int duration = problem.getRequests().get(i).getDurationMinutes();
            LocalDateTime start = MONDAY.atTime(9, 0).plusMinutes((long) (problem.getRequests().size() - i - 1) * duration);
            appointments.add(assignment(problem, i, new TimeSlot(start, start.plusMinutes(duration))));
        }
        return new Schedule(appointments);
    }

    private static Schedule overlappingSchedule(OptimizationProblem problem) {
        List<Appointment> appointments = new ArrayList<>();
        for (int i = 0; i < problem.getRequests().size(); i++) {
            appointments.add(assignment(problem, i, slot(9, 0, 9, 30)));
        }
        return new Schedule(appointments);
    }

    private static Appointment assignment(OptimizationProblem problem, int index, TimeSlot slot) {
        return new Appointment(problem.getRequests().get(index), problem.getDoctors().get(0), problem.getRooms().get(0), slot);
    }

    private static TimeSlot slot(int sh, int sm, int eh, int em) {
        return new TimeSlot(MONDAY.atTime(sh, sm), MONDAY.atTime(eh, em));
    }
}
