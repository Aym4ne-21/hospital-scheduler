package com.hospitalscheduler.service;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import com.hospitalscheduler.persistence.CoreModelMapper;
import com.hospitalscheduler.repository.*;
import java.time.*;
import java.util.*;

final class ServiceFixtures {
    static final LocalDate MONDAY = LocalDate.of(2026, 11, 16);
    static HospitalWeek week() {
        var window = new HospitalWeek.Window(MONDAY.atTime(8, 0).toInstant(ZoneOffset.UTC), MONDAY.atTime(12, 0).toInstant(ZoneOffset.UTC));
        return new HospitalWeek(new HospitalWeek.Hospital(1, "hospital", "Hospital", ZoneOffset.UTC), MONDAY,
                List.of(new HospitalWeek.Department(1, "department", "Department")),
                List.of(new HospitalWeek.Specialty(1, "cardio", "department", "Cardiology")),
                List.of(new HospitalWeek.Doctor(1, "doctor", "department", "Doctor", "", List.of("cardio"), List.of(window), List.of(), List.of())),
                List.of(new HospitalWeek.RoomType(1, "consult", "Consultation")), List.of(),
                List.of(new HospitalWeek.Room(1, "room", "department", "consult", "Room", List.of())),
                List.of(new HospitalWeek.Patient(1, "patient1", "Patient 1", "", List.of(window), List.of()),
                        new HospitalWeek.Patient(2, "patient2", "Patient 2", "", List.of(window), List.of())),
                List.of(new HospitalWeek.Request(1, "request1", "patient1", "cardio", null, 30, HospitalWeek.Urgency.URGENT,
                                window.startsAt(), HospitalWeek.RequestStatus.OPEN, List.of(window), List.of()),
                        new HospitalWeek.Request(2, "request2", "patient2", "cardio", null, 30, HospitalWeek.Urgency.ROUTINE,
                                window.startsAt(), HospitalWeek.RequestStatus.OPEN, List.of(window), List.of())));
    }
    static OptimizationRequest request(RunControl control) {
        OptimizationProblem p = new CoreModelMapper().toProblem(week());
        Schedule seed = new GreedyScheduleConstructor(MONDAY).createSeed(p, List.of());
        return new OptimizationRequest(p, new OptimizationParameters(42, 100), new DefaultFitnessEvaluator(), seed,
                Set.of(), new StoppingPolicy(100, Optional.empty(), OptionalInt.empty()), control);
    }
    static OptimizationResult result(OptimizationRequest r, StoppingPolicy.StopReason reason) {
        FitnessBreakdown fitness = r.fitnessEvaluator().evaluate(r.problem(), r.initialSchedule());
        return new OptimizationResult(r.initialSchedule(), fitness, List.of(fitness),
                fitness.hardViolations() == 0 ? OptimizationStatus.FEASIBLE : OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND,
                reason, 0, 1, r.runControl().activeTime(), r.runControl().wallTime());
    }
    private ServiceFixtures() { }
}
