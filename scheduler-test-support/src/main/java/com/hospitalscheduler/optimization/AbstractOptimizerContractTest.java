package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.AppointmentRequest;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Patient;
import com.hospitalscheduler.model.Room;
import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.model.TimeSlot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public abstract class AbstractOptimizerContractTest {

    private static final LocalDateTime MONDAY = LocalDateTime.of(2026, 11, 16, 0, 0);
    private static final double EPSILON = 1e-6;

    protected FitnessEvaluator fitnessEvaluator;
    protected OptimizationProblem sampleProblem;
    protected Schedule sampleInitialSchedule;

    // Factory Method (GoF): each algorithm test subclass returns its own Optimizer instance
    protected abstract Optimizer createOptimizer();

    @BeforeEach
    protected void setUpContractFixture() {
        fitnessEvaluator = new DefaultFitnessEvaluator();
        sampleProblem = buildSampleProblem();
        sampleInitialSchedule = buildInitialSchedule(sampleProblem);
    }

    /**
     * Every optimizer must expose a meaningful name.
     *
     * This is part of the Optimizer contract and is useful for
     * logging, progress reporting and identifying the algorithm.
     */
    @Test
    protected void exposesNonBlankOptimizerName() {
        Optimizer optimizer = createOptimizer();

        assertNotNull(optimizer.getName());
        assertFalse(optimizer.getName().isBlank());
    }

    /**
     * The optimizer must preserve all requests and must never return
     * a solution worse than the schedule it started from.
     *
     * This guarantees that optimization is non-destructive:
     * even if no improvement is found, the initial solution remains valid.
     */
    @Test
    protected void neverReturnsResultWorseThanInitialScheduleAndKeepsAllRequests() {
        Optimizer optimizer = createOptimizer();
        OptimizationRequest request = buildRequest(42L, 10, Set.of());

        FitnessBreakdown initialFitness = fitnessEvaluator.evaluate(sampleProblem, sampleInitialSchedule);
        OptimizationResult result = optimizer.optimize(request, progress -> { });

        assertNotNull(result);
        assertTrue(ScheduleCompletenessValidator.isComplete(sampleProblem, result.bestSchedule()));
        // The best result returned must never be worse than the initial schedule
        assertFalse(initialFitness.isBetterThan(result.bestFitness()));
    }

    /**
     * With no optimization iterations available, the optimizer must
     * terminate immediately while preserving the quality and completeness
     * of the initial schedule.
     */
    @Test
    protected void zeroIterationBudgetTerminatesAndPreservesInitialQuality() {
        Optimizer optimizer = createOptimizer();
        OptimizationRequest request = buildRequest(42L, 0, Set.of());

        FitnessBreakdown initialFitness = fitnessEvaluator.evaluate(sampleProblem, sampleInitialSchedule);
        OptimizationResult result = optimizer.optimize(request, progress -> { });

        assertTrue(ScheduleCompletenessValidator.isComplete(sampleProblem, result.bestSchedule()));
        assertFalse(initialFitness.isBetterThan(result.bestFitness()));
    }

    /**
     * Locked appointments are constraints: the optimizer may optimize
     * the rest of the schedule but must not move a locked appointment.
     *
     * We verify the complete assignment:
     * doctor + room + start time + end time.
     */
    @Test
    protected void preservesLockedAppointmentsFromInitialSchedule() {
        Optimizer optimizer = createOptimizer();
        long lockedRequestId = 1L;
        OptimizationRequest request = buildRequest(42L, 10, Set.of(lockedRequestId));

        Appointment expectedLocked = findAppointment(sampleInitialSchedule, lockedRequestId);
        OptimizationResult result = optimizer.optimize(request, progress -> { });
        Appointment actualLocked = findAppointment(result.bestSchedule(), lockedRequestId);

        // Locked appointment must keep its exact (doctor, room, start, end)
        assertEquals(expectedLocked.getDoctor().getId(), actualLocked.getDoctor().getId());
        assertEquals(expectedLocked.getRoom().getId(), actualLocked.getRoom().getId());
        assertEquals(expectedLocked.getTimeSlot().getStart(), actualLocked.getTimeSlot().getStart());
        assertEquals(expectedLocked.getTimeSlot().getEnd(), actualLocked.getTimeSlot().getEnd());
    }

    /**
     * The optimizer must be deterministic when given the same seed
     * and iteration budget.
     *
     * Two independent optimizer instances should therefore produce
     * exactly the same fitness and schedule.
     */
    @Test
    protected void sameSeedAndIterationQuotaProduceIdenticalSchedule() {
        Optimizer firstOptimizer = createOptimizer();
        Optimizer secondOptimizer = createOptimizer();

        OptimizationRequest firstRequest = buildRequest(12345L, 15, Set.of());
        OptimizationRequest secondRequest = buildRequest(12345L, 15, Set.of());

        OptimizationResult firstResult = firstOptimizer.optimize(firstRequest, progress -> { });
        OptimizationResult secondResult = secondOptimizer.optimize(secondRequest, progress -> { });

        assertEquals(
                firstResult.bestFitness().hardViolations(),
                secondResult.bestFitness().hardViolations()
        );
        assertEquals(
                firstResult.bestFitness().softCost(),
                secondResult.bestFitness().softCost(),
                EPSILON
        );
        assertEquals(
                CanonicalScheduleSerializer.serialize(firstResult.bestSchedule()),
                CanonicalScheduleSerializer.serialize(secondResult.bestSchedule())
        );
    }

    /**
     * Verifies that optimization progress is consistent:
     *
     * 1. The reported best fitness matches the actual best schedule.
     * 2. The optimizer records progress and history.
     * 3. The retained best fitness never gets worse over time.
     * 4. The final history entry matches the returned best result.
     */
    @Test
    protected void historyIsNonEmptyMonotonicAndMatchesEvaluatedBestSchedule() {
        Optimizer optimizer = createOptimizer();
        OptimizationRequest request = buildRequest(42L, 10, Set.of());

        List<OptimizationProgress> notifications = new ArrayList<>();
        OptimizationResult result = optimizer.optimize(request, notifications::add);

        FitnessBreakdown evaluatedBest = fitnessEvaluator.evaluate(sampleProblem, result.bestSchedule());
        assertEquals(evaluatedBest.hardViolations(), result.bestFitness().hardViolations());
        assertEquals(evaluatedBest.softCost(), result.bestFitness().softCost(), EPSILON);

        List<FitnessBreakdown> history = result.history();
        assertFalse(history.isEmpty());
        assertFalse(notifications.isEmpty());

        for (int i = 0; i < history.size() - 1; i++) {
            FitnessBreakdown current = history.get(i);
            FitnessBreakdown next = history.get(i + 1);
            // The retained best fitness must never degrade from iteration i to i+1
            assertFalse(current.isBetterThan(next));
        }

        FitnessBreakdown lastInHistory = history.get(history.size() - 1);
        assertEquals(result.bestFitness().hardViolations(), lastInHistory.hardViolations());
        assertEquals(result.bestFitness().softCost(), lastInHistory.softCost(), EPSILON);
    }

    /**
     * With a zero active-time budget, the optimizer must terminate immediately
     * with TIME_LIMIT while preserving schedule completeness and initial quality.
     */
    @Test
    protected void zeroElapsedTimeBudgetStopsWithTimeLimitAndPreservesInitialQuality() {
        Optimizer optimizer = createOptimizer();
        AtomicLong clockNanos = new AtomicLong(0L);
        RunControl control = new RunControl(clockNanos::get);
        OptimizationRequest request = new OptimizationRequest(
                sampleProblem,
                new OptimizationParameters(42L, 100),
                fitnessEvaluator,
                sampleInitialSchedule,
                Set.of(),
                new StoppingPolicy(100, Optional.of(Duration.ZERO), OptionalInt.empty()),
                control
        );

        FitnessBreakdown initialFitness = fitnessEvaluator.evaluate(sampleProblem, sampleInitialSchedule);
        OptimizationResult result = optimizer.optimize(request, progress -> { });

        assertEquals(0, result.completedIterations());
        assertEquals(StoppingPolicy.StopReason.TIME_LIMIT, result.stopReason());
        assertTrue(ScheduleCompletenessValidator.isComplete(sampleProblem, result.bestSchedule()));
        assertFalse(initialFitness.isBetterThan(result.bestFitness()));
    }

    /**
     * When the monotonic clock crosses maxActiveTime during search, the optimizer
     * must stop cooperatively before exhausting its iteration limit.
     */
    @Test
    protected void elapsedTimeBudgetStopsWhenClockCrossesDeadline() {
        Optimizer optimizer = createOptimizer();
        AtomicLong clockNanos = new AtomicLong(0L);
        AtomicInteger evaluations = new AtomicInteger(0);
        RunControl control = new RunControl(clockNanos::get);
        Duration deadline = Duration.ofMillis(50);

        FitnessEvaluator timedEvaluator = (problem, schedule) -> {
            if (evaluations.incrementAndGet() >= 2) {
                clockNanos.set(Duration.ofMillis(100).toNanos());
            }
            return fitnessEvaluator.evaluate(problem, schedule);
        };

        OptimizationRequest request = new OptimizationRequest(
                sampleProblem,
                new OptimizationParameters(42L, 100),
                timedEvaluator,
                sampleInitialSchedule,
                Set.of(),
                new StoppingPolicy(100, Optional.of(deadline), OptionalInt.empty()),
                control
        );

        FitnessBreakdown initialFitness = fitnessEvaluator.evaluate(sampleProblem, sampleInitialSchedule);
        OptimizationResult result = optimizer.optimize(request, progress -> { });

        assertTrue(result.completedIterations() < 100);
        assertTrue(ScheduleCompletenessValidator.isComplete(sampleProblem, result.bestSchedule()));
        assertFalse(initialFitness.isBetterThan(result.bestFitness()));
        assertTrue(
                result.stopReason() == StoppingPolicy.StopReason.TIME_LIMIT
                        || result.stopReason() == StoppingPolicy.StopReason.COMPLETED
                        || result.stopReason() == StoppingPolicy.StopReason.LOCAL_OPTIMUM
                        || result.stopReason() == StoppingPolicy.StopReason.EXHAUSTIVE_SEARCH
        );
    }

    /**
     * With a zero stagnation limit, the optimizer must stop immediately
     * with STAGNATION_LIMIT while preserving schedule completeness and initial quality.
     */
    @Test
    protected void stagnationLimitStopsWhenNoImprovementOccurs() {
        Optimizer optimizer = createOptimizer();
        OptimizationRequest request = new OptimizationRequest(
                sampleProblem,
                new OptimizationParameters(42L, 100),
                fitnessEvaluator,
                sampleInitialSchedule,
                Set.of(),
                new StoppingPolicy(100, Optional.empty(), OptionalInt.of(0)),
                new RunControl()
        );

        FitnessBreakdown initialFitness = fitnessEvaluator.evaluate(sampleProblem, sampleInitialSchedule);
        OptimizationResult result = optimizer.optimize(request, progress -> { });

        assertEquals(0, result.completedIterations());
        assertEquals(StoppingPolicy.StopReason.STAGNATION_LIMIT, result.stopReason());
        assertTrue(ScheduleCompletenessValidator.isComplete(sampleProblem, result.bestSchedule()));
        assertFalse(initialFitness.isBetterThan(result.bestFitness()));
    }

    /**
     * Builds a standard optimization request used by all contract tests.
     *
     * Keeping request construction in one place ensures that every test
     * uses the same problem, evaluator and initial schedule.
     */
    protected OptimizationRequest buildRequest(long seed, int maxIterations, Set<Long> lockedRequestIds) {
        return new OptimizationRequest(
                sampleProblem,
                new OptimizationParameters(seed, maxIterations),
                fitnessEvaluator,
                sampleInitialSchedule,
                lockedRequestIds,
                new StoppingPolicy(maxIterations, Optional.empty(), OptionalInt.empty()),
                new RunControl()
        );
    }

    /**
     * Creates a small deterministic optimization problem used by the
     * entire optimizer contract.
     *
     * The scenario intentionally contains:
     * - 2 cardiologists
     * - 2 rooms with different capabilities
     * - 3 appointment requests
     * - different priorities and required equipment
     *
     * This gives the optimizer enough constraints to exercise its
     * scheduling behavior without making the tests unnecessarily complex.
     */
    protected OptimizationProblem buildSampleProblem() {
        Doctor cardio1 = new Doctor(
                10L, "Dr. House", "Cardiology",
                List.of(slot(8, 0, 12, 0)),
                List.of(slot(10, 0, 10, 30))
        );
        Doctor cardio2 = new Doctor(
                20L, "Dr. Wilson", "Cardiology",
                List.of(slot(8, 0, 12, 0)),
                List.of()
        );

        Room room1 = new Room(100L, "Room 101", Set.of("ECG", "ULTRASOUND"));
        Room room2 = new Room(200L, "Room 102", Set.of("ECG"));

        AppointmentRequest req1 = new AppointmentRequest(
                1L, new Patient(1L, "Alice"), "Cardiology", 30, 4,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        AppointmentRequest req2 = new AppointmentRequest(
                2L, new Patient(2L, "Bob"), "Cardiology", 30, 2,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG", "ULTRASOUND")
        );
        AppointmentRequest req3 = new AppointmentRequest(
                3L, new Patient(3L, "Charlie"), "Cardiology", 30, 1,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );

        return new OptimizationProblem(
                List.of(cardio1, cardio2),
                List.of(room1, room2),
                List.of(req1, req2, req3)
        );
    }

    /**
     * Creates the baseline schedule given to the optimizer.
     *
     * The schedule is intentionally not optimal: all appointments use
     * the same doctor and room and are placed sequentially.
     *
     * This gives the optimizer an opportunity to improve the solution,
     * while still providing a valid starting point for the contract tests.
     */
    protected Schedule buildInitialSchedule(OptimizationProblem problem) {
        Doctor doctor1 = problem.getDoctors().get(0);
        Room room1 = problem.getRooms().get(0);
        List<AppointmentRequest> requests = problem.getRequests();

        return new Schedule(List.of(
                new Appointment(requests.get(0), doctor1, room1, slot(8, 30, 9, 0)),
                new Appointment(requests.get(1), doctor1, room1, slot(9, 0, 9, 30)),
                new Appointment(requests.get(2), doctor1, room1, slot(9, 30, 10, 0))
        ));
    }

    protected static TimeSlot slot(int startHour, int startMinute, int endHour, int endMinute) {
        return new TimeSlot(
                MONDAY.withHour(startHour).withMinute(startMinute),
                MONDAY.withHour(endHour).withMinute(endMinute)
        );
    }

    private static Appointment findAppointment(Schedule schedule, long requestId) {
        return schedule.getAppointments().stream()
                .filter(appointment -> appointment.getRequest().getId() == requestId)
                .findFirst()
                .orElseThrow();
    }
}
