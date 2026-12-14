package com.hospitalscheduler.optimization.tabu;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class TabuSearchOptimizerTest {
    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 30);

    @Test
    void crossesAWorseNeighborToEscapeALocalOptimum() {
        OptimizationProblem problem = problem();
        Schedule initial = schedule(problem, 1, 1);
        // Doctor and room must both change. Either single change is worse.
        FitnessEvaluator evaluator = (p, s) -> new FitnessBreakdown(0,
                !startsAtNine(s) ? 100 : at(s, 2, 2) ? 0 : at(s, 1, 1) ? 10 : 20);
        OptimizationResult result = run(problem, initial, evaluator, new TabuSearchConfig(3, true, false, 2), 4);
        assertEquals(0, result.bestFitness().softCost());
        assertEquals(OptimizationStatus.FEASIBLE, result.status());
        assertTrue(at(result.bestSchedule(), 2, 2));
    }

    @Test
    void tabuReturnIsRejectedUntilItsTenureExpires() {
        List<Integer> baselineVisits = new ArrayList<>();
        FitnessEvaluator evaluator = (p, s) -> {
            baselineVisits.add(startsAtNine(s) && at(s, 1, 1) ? 1 : 0);
            return new FitnessBreakdown(0, !startsAtNine(s) ? 100 : at(s, 1, 1) ? 0 : 1);
        };
        OptimizationProblem problem = problem();
        run(problem, schedule(problem, 1, 1), evaluator, new TabuSearchConfig(2, false, false, 2), 2);
        // Initial score only: the reverse of the first accepted move must be skipped.
        assertEquals(1, Collections.frequency(baselineVisits, 1));
    }

    @Test
    void aspirationAllowsATabuMoveOnlyWhenItImprovesTheGlobalBest() {
        TabuList tabu = new TabuList(2);
        MoveDescriptor move = new MoveDescriptor.ChangeRoom(1, 1);
        tabu.remember(move, 0);
        assertFalse(tabu.allows(move, 1, true, new FitnessBreakdown(0, 5), new FitnessBreakdown(0, 4)));
        assertFalse(tabu.allows(move, 1, true, new FitnessBreakdown(0, 4), new FitnessBreakdown(0, 4)));
        assertTrue(tabu.allows(move, 1, true, new FitnessBreakdown(0, 3), new FitnessBreakdown(0, 4)));
        assertFalse(tabu.allows(move, 1, false, new FitnessBreakdown(0, 3), new FitnessBreakdown(0, 4)));
        assertTrue(tabu.allows(move, 3, false, new FitnessBreakdown(0, 5), new FitnessBreakdown(0, 4)));
    }

    @Test
    void aspirationReopensAForbiddenDoctorWhenItReachesANewBest() {
        OptimizationProblem problem = problem();
        FitnessEvaluator evaluator = (p, s) -> {
            boolean later = s.getAppointments().get(0).getTimeSlot().getStart().equals(MONDAY.atTime(9, 30));
            double cost = 100;
            if (startsAtNine(s)) {
                if (at(s, 1, 1)) cost = 10;
                if (at(s, 2, 1)) cost = 11;
                if (at(s, 2, 2)) cost = 12;
            }
            if (later && at(s, 2, 2)) cost = 13;
            if (later && at(s, 1, 2)) cost = 0;
            return new FitnessBreakdown(0, cost);
        };
        for (boolean aspiration : List.of(false, true)) {
            OptimizationResult result = run(problem, schedule(problem, 1, 1), evaluator,
                    new TabuSearchConfig(5, aspiration, false, 20), 4);
            assertEquals(aspiration ? 0 : 10, result.bestFitness().softCost());
        }
    }

    @Test
    void memoryBlocksTheInverseOfEachSharedMove() {
        OptimizationProblem problem = problem();
        Schedule before = schedule(problem, 1, 1);
        List<MoveDescriptor> moves = List.of(
                new MoveDescriptor.MoveAppointment(1, MONDAY.atTime(9, 30)),
                new MoveDescriptor.ChangeDoctor(1, 2), new MoveDescriptor.ChangeRoom(1, 2));
        for (MoveDescriptor move : moves) {
            Schedule changed = move.applyTo(before, problem, Set.of());
            MoveDescriptor inverse = TabuList.inverse(move, before);
            assertEquals(CanonicalScheduleSerializer.serialize(before),
                    CanonicalScheduleSerializer.serialize(inverse.applyTo(changed, problem, Set.of())));
        }
        var swap = new MoveDescriptor.SwapAppointments(1, 2);
        assertEquals(swap, TabuList.inverse(swap, before));
    }

    @Test
    void diversificationVisitsADifferentAreaAfterStagnation() {
        OptimizationProblem problem = problem();
        List<String> ordinary = acceptedTrace(problem, false);
        List<String> diversified = acceptedTrace(problem, true);
        assertNotEquals(ordinary, diversified);
        assertEquals(diversified, acceptedTrace(problem, true));
    }

    private static List<String> acceptedTrace(OptimizationProblem problem, boolean diversify) {
        List<String> trace = new ArrayList<>();
        // A flat landscape stalls; changing the current schedule changes the next scan's trace.
        FitnessEvaluator evaluator = (p, s) -> {
            trace.add(CanonicalScheduleSerializer.serialize(s));
            return new FitnessBreakdown(0, 1);
        };
        run(problem, schedule(problem, 1, 1), evaluator, new TabuSearchConfig(2, false, diversify, 1), 3);
        return trace;
    }

    @Test
    void stoppedRunsPreserveTheirBestAndKeepLocks() {
        OptimizationProblem problem = problem();
        Schedule initial = schedule(problem, 1, 1);
        AtomicLong clock = new AtomicLong();
        RunControl control = new RunControl(clock::get);
        OptimizationRequest request = new OptimizationRequest(problem, new OptimizationParameters(42, 100),
                new DefaultFitnessEvaluator(), initial, Set.of(1L),
                new StoppingPolicy(100, Optional.of(Duration.ofNanos(10)), OptionalInt.empty()), control);
        OptimizationResult result = new TabuSearchOptimizer(MONDAY).optimize(request, progress -> clock.set(10));
        assertEquals(StoppingPolicy.StopReason.TIME_LIMIT, result.stopReason());
        assertSame(initial, result.bestSchedule());
        assertEquals(0, result.completedIterations());
    }

    @Test
    void allLockedOrEmptyProblemsFinishWithoutChangingTheSchedule() {
        for (OptimizationProblem problem : List.of(problem(), new OptimizationProblem(List.of(), List.of(), List.of()))) {
            Schedule initial = problem.getRequests().isEmpty() ? new Schedule(List.of()) : schedule(problem, 1, 1);
            Set<Long> locks = problem.getRequests().isEmpty() ? Set.of() : Set.of(1L);
            OptimizationRequest request = new OptimizationRequest(problem, new OptimizationParameters(42, 5),
                    new DefaultFitnessEvaluator(), initial, locks,
                    new StoppingPolicy(5, Optional.empty(), OptionalInt.empty()), new RunControl());
            OptimizationResult result = new TabuSearchOptimizer(MONDAY).optimize(request, progress -> {});
            assertEquals(StoppingPolicy.StopReason.COMPLETED, result.stopReason());
            assertSame(initial, result.bestSchedule());
        }
    }

    @Test
    void cancellationAndTimeLimitDuringAScanRetainTheBestEvaluatedSchedule() {
        for (boolean cancel : List.of(false, true)) {
            OptimizationProblem problem = problem();
            AtomicLong clock = new AtomicLong();
            RunControl control = new RunControl(clock::get);
            FitnessEvaluator evaluator = (p, s) -> {
                if (clock.addAndGet(10) == 20 && cancel) control.cancel();
                return new DefaultFitnessEvaluator().evaluate(p, s);
            };
            OptimizationRequest request = new OptimizationRequest(problem, new OptimizationParameters(42, 10),
                    evaluator, schedule(problem, 1, 1), Set.of(),
                    new StoppingPolicy(10, Optional.of(Duration.ofNanos(cancel ? 100 : 20)), OptionalInt.empty()), control);
            OptimizationResult result = new TabuSearchOptimizer(MONDAY).optimize(request, progress -> {});
            assertEquals(cancel ? StoppingPolicy.StopReason.CANCELLED : StoppingPolicy.StopReason.TIME_LIMIT,
                    result.stopReason());
            assertEquals(2, result.evaluationCount());
            assertEquals(0, result.completedIterations());
            assertEquals(0, result.bestFitness().hardViolations());
            assertEquals(result.bestFitness(), result.history().get(result.history().size() - 1));
        }
    }

    @Test
    void honorsStagnationAndPreservesTheInterruptionFlag() {
        OptimizationProblem problem = problem();
        OptimizationRequest request = new OptimizationRequest(problem, new OptimizationParameters(42, 10),
                (p, s) -> new FitnessBreakdown(0, 1), schedule(problem, 1, 1), Set.of(),
                new StoppingPolicy(10, Optional.empty(), OptionalInt.of(2)), new RunControl());
        assertEquals(StoppingPolicy.StopReason.STAGNATION_LIMIT,
                new TabuSearchOptimizer(MONDAY).optimize(request, progress -> {}).stopReason());
        try {
            Thread.currentThread().interrupt();
            assertEquals(StoppingPolicy.StopReason.INTERRUPTED,
                    new TabuSearchOptimizer(MONDAY).optimize(request, progress -> {}).stopReason());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void resumesAPausedRun() throws Exception {
        OptimizationProblem problem = problem();
        RunControl control = new RunControl();
        control.pause();
        OptimizationRequest request = new OptimizationRequest(problem, new OptimizationParameters(42, 2),
                new DefaultFitnessEvaluator(), schedule(problem, 1, 1), Set.of(),
                new StoppingPolicy(2, Optional.empty(), OptionalInt.empty()), control);
        var executor = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        try {
            var result = executor.submit(() -> new TabuSearchOptimizer(MONDAY).optimize(request,
                    progress -> started.countDown()));
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertFalse(result.isDone());
            control.resume();
            assertEquals(StoppingPolicy.StopReason.ITERATION_LIMIT, result.get(2, TimeUnit.SECONDS).stopReason());
        } finally {
            control.cancel();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void settingsAndRegistrationValidateAndCreateIndependentEngines() {
        var registration = TabuSearchOptimizer.registration();
        var registry = new OptimizerRegistry(List.of(registration));
        assertEquals(new TabuSearchConfig(3, false, true, 4),
                TabuSearchConfig.fromJson("{ \"diversificationAfter\":4, \"tenure\":3, \"aspiration\":false }"));
        assertEquals(TabuSearchConfig.defaults(), TabuSearchConfig.fromJson("{}"));
        assertNotSame(registry.create("tabu.v1", MONDAY, "{}"), registry.create("tabu.v1", MONDAY, "{}"));
        for (String json : List.of("[]", "{\"unknown\":1}", "{\"tenure\":0}", "{\"aspiration\":1}",
                "{\"tenure\":2,}", "{\"tenure\":1,\"tenure\":2}", "{\"diversificationAfter\":-1}")) {
            assertThrows(IllegalArgumentException.class, () -> TabuSearchConfig.fromJson(json), json);
        }
    }

    private static OptimizationResult run(OptimizationProblem problem, Schedule initial, FitnessEvaluator evaluator,
                                          TabuSearchConfig config, int iterations) {
        OptimizationRequest request = new OptimizationRequest(problem, new OptimizationParameters(42, iterations),
                evaluator, initial, Set.of(),
                new StoppingPolicy(iterations, Optional.empty(), OptionalInt.empty()), new RunControl());
        return new TabuSearchOptimizer(MONDAY, config).optimize(request, progress -> {});
    }

    private static OptimizationProblem problem() {
        var window = new TimeSlot(MONDAY.atTime(9, 0), MONDAY.atTime(10, 0));
        return new OptimizationProblem(
                List.of(new Doctor(1, "A", "Cardiology", List.of(window), List.of()),
                        new Doctor(2, "B", "Cardiology", List.of(window), List.of())),
                List.of(new Room(1, "A", Set.of()), new Room(2, "B", Set.of())),
                List.of(new AppointmentRequest(1, new Patient(1, "P"), "Cardiology", 30, 1, List.of(window), Set.of())));
    }

    private static Schedule schedule(OptimizationProblem problem, long doctor, long room) {
        return new Schedule(List.of(new Appointment(problem.getRequests().get(0),
                problem.getDoctors().stream().filter(d -> d.getId() == doctor).findFirst().orElseThrow(),
                problem.getRooms().stream().filter(r -> r.getId() == room).findFirst().orElseThrow(),
                new TimeSlot(MONDAY.atTime(9, 0), MONDAY.atTime(9, 30)))));
    }

    private static boolean at(Schedule schedule, long doctor, long room) {
        Appointment appointment = schedule.getAppointments().get(0);
        return appointment.getDoctor().getId() == doctor && appointment.getRoom().getId() == room;
    }

    private static boolean startsAtNine(Schedule schedule) {
        return schedule.getAppointments().get(0).getTimeSlot().getStart().equals(MONDAY.atTime(9, 0));
    }
}
