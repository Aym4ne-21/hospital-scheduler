package com.hospitalscheduler.optimization.genetic;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.common.EvaluatedSchedule;
import java.time.*;
import java.util.*;

final class GeneticTestInputs {
    static final LocalDate MONDAY = LocalDate.of(2026, 11, 16);
    static TimeSlot slot(int start) { return new TimeSlot(MONDAY.atStartOfDay().plusMinutes(start), MONDAY.atStartOfDay().plusMinutes(start + 30)); }
    static OptimizationProblem problem() {
        TimeSlot hours = new TimeSlot(MONDAY.atTime(8, 0), MONDAY.atTime(12, 0));
        Doctor doctor = new Doctor(1, "Doctor", "cardio", List.of(hours), List.of());
        Room room = new Room(1, "Room", Set.of());
        return new OptimizationProblem(List.of(doctor), List.of(room), List.of(
                new AppointmentRequest(2, new Patient(2, "Second"), "cardio", 30, 1, List.of(hours), Set.of()),
                new AppointmentRequest(1, new Patient(1, "First"), "cardio", 30, 2, List.of(hours), Set.of())));
    }
    static Schedule schedule(OptimizationProblem p, int first, int second) {
        return new Schedule(List.of(new Appointment(p.getRequests().get(0), p.getDoctors().get(0), p.getRooms().get(0), slot(second)),
                new Appointment(p.getRequests().get(1), p.getDoctors().get(0), p.getRooms().get(0), slot(first))));
    }
    static OptimizationRequest request(FitnessEvaluator evaluator, int budget, Set<Long> locks, RunControl control) {
        OptimizationProblem p = problem();
        return new OptimizationRequest(p, new OptimizationParameters(42, budget), evaluator, schedule(p, 540, 570), locks,
                new StoppingPolicy(budget, Optional.empty(), OptionalInt.empty()), control);
    }
    static GeneticConfig config(GeneticConfig.Initialization initialization, GeneticConfig.Selection selection,
                                GeneticConfig.Crossover crossover, int size, int elites, int repair, double fraction, int quota) {
        return new GeneticConfig(size, initialization, selection, 2, crossover, 1, 1, elites, repair, 16, fraction, quota);
    }
    static Harness harness(OptimizationRequest request, Random random, long quota) {
        EvaluatedSchedule initial = new EvaluatedSchedule(request.initialSchedule(), request.fitnessEvaluator().evaluate(request.problem(), request.initialSchedule()));
        OptimizationRunTracker tracker = OptimizationRunTracker.start(UUID.randomUUID(), request.runControl(), initial.schedule(), initial.fitness(), p -> { });
        return new Harness(initial, tracker, LocalSearchContext.bounded(request, new Neighborhood(MONDAY), random, tracker, quota));
    }
    record Harness(EvaluatedSchedule initial, OptimizationRunTracker tracker, LocalSearchContext context) { }
    private GeneticTestInputs() { }
}
