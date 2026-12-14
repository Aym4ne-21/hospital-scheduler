package com.hospitalscheduler.optimization.hillClimbing;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.AppointmentRequest;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Patient;
import com.hospitalscheduler.model.Room;
import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.model.TimeSlot;
import com.hospitalscheduler.optimization.DefaultFitnessEvaluator;
import com.hospitalscheduler.optimization.FitnessBreakdown;
import com.hospitalscheduler.optimization.Neighborhood;
import com.hospitalscheduler.optimization.OptimizationParameters;
import com.hospitalscheduler.optimization.OptimizationProblem;
import com.hospitalscheduler.optimization.OptimizationRequest;
import com.hospitalscheduler.optimization.OptimizationRunTracker;
import com.hospitalscheduler.optimization.RunControl;
import com.hospitalscheduler.optimization.StoppingPolicy;
import com.hospitalscheduler.optimization.common.EvaluatedSchedule;
import com.hospitalscheduler.optimization.genetic.LocalSearchContext;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HillClimbingLocalImproverTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 16);

    @Test
    void improvesScoredChildWithinLocalEvaluationBudgetAndPreservesLocks() {
        LocalDateTime start8 = MONDAY.atTime(8, 0);
        TimeSlot shift = new TimeSlot(start8, start8.plusHours(4));

        Doctor doc1 = new Doctor(10L, "Dr. House", "Cardiology", List.of(shift), List.of());
        Doctor doc2 = new Doctor(20L, "Dr. Wilson", "Cardiology", List.of(shift), List.of());
        Room room1 = new Room(100L, "Room 101", Set.of("ECG"));
        Room room2 = new Room(200L, "Room 102", Set.of("ECG"));

        AppointmentRequest req1 = new AppointmentRequest(
                1L, new Patient(1L, "Alice"), "Cardiology", 30, 4, List.of(shift), Set.of("ECG"));
        AppointmentRequest req2 = new AppointmentRequest(
                2L, new Patient(2L, "Bob"), "Cardiology", 30, 2, List.of(shift), Set.of("ECG"));

        OptimizationProblem problem = new OptimizationProblem(
                List.of(doc1, doc2), List.of(room1, room2), List.of(req1, req2));

        // Child has a double collision at 08:00 on doc1/room1; req1 is locked
        Schedule childSchedule = new Schedule(List.of(
                new Appointment(req1, doc1, room1, new TimeSlot(start8, start8.plusMinutes(30))),
                new Appointment(req2, doc1, room1, new TimeSlot(start8, start8.plusMinutes(30)))
        ));

        DefaultFitnessEvaluator evaluator = new DefaultFitnessEvaluator();
        FitnessBreakdown childFitness = evaluator.evaluate(problem, childSchedule);
        EvaluatedSchedule scoredChild = new EvaluatedSchedule(childSchedule, childFitness);

        OptimizationRequest request = new OptimizationRequest(
                problem,
                new OptimizationParameters(42L, 10),
                evaluator,
                childSchedule,
                Set.of(1L),
                new StoppingPolicy(10, Optional.empty(), OptionalInt.empty()),
                new RunControl()
        );

        OptimizationRunTracker tracker = OptimizationRunTracker.start(
                UUID.randomUUID(), request.runControl(), childSchedule, childFitness, p -> { });

        long maxLocalEvaluations = 40;
        LocalSearchContext context = LocalSearchContext.bounded(
                request, new Neighborhood(MONDAY), new Random(42L), tracker, maxLocalEvaluations);

        HillClimbingLocalImprover improver = new HillClimbingLocalImprover();
        EvaluatedSchedule improved = improver.improve(scoredChild, context);

        assertTrue(improved.fitness().isBetterThan(scoredChild.fitness()));
        assertTrue(context.evaluationCount() > 0 && context.evaluationCount() <= maxLocalEvaluations);
        assertEquals(improved.fitness().hardViolations(), tracker.bestFitness().hardViolations());

        // Locked request 1 must stay untouched
        Appointment lockedAfter = improved.schedule().getAppointments().stream()
                .filter(a -> a.getRequest().getId() == 1L)
                .findFirst()
                .orElseThrow();
        assertEquals(doc1.getId(), lockedAfter.getDoctor().getId());
        assertEquals(room1.getId(), lockedAfter.getRoom().getId());
        assertEquals(start8, lockedAfter.getTimeSlot().getStart());
    }

    @Test
    void zeroEvaluationQuotaReturnsInitialChildUnchanged() {
        LocalDateTime start8 = MONDAY.atTime(8, 0);
        TimeSlot shift = new TimeSlot(start8, start8.plusHours(4));

        Doctor doc1 = new Doctor(10L, "Dr. House", "Cardiology", List.of(shift), List.of());
        Room room1 = new Room(100L, "Room 101", Set.of("ECG"));
        AppointmentRequest req1 = new AppointmentRequest(
                1L, new Patient(1L, "Alice"), "Cardiology", 30, 4, List.of(shift), Set.of("ECG"));

        OptimizationProblem problem = new OptimizationProblem(
                List.of(doc1), List.of(room1), List.of(req1));
        Schedule childSchedule = new Schedule(List.of(
                new Appointment(req1, doc1, room1, new TimeSlot(start8.plusHours(1), start8.plusMinutes(90)))
        ));

        DefaultFitnessEvaluator evaluator = new DefaultFitnessEvaluator();
        FitnessBreakdown childFitness = evaluator.evaluate(problem, childSchedule);
        EvaluatedSchedule scoredChild = new EvaluatedSchedule(childSchedule, childFitness);

        OptimizationRequest request = new OptimizationRequest(
                problem,
                new OptimizationParameters(42L, 10),
                evaluator,
                childSchedule,
                Set.of(),
                new StoppingPolicy(10, Optional.empty(), OptionalInt.empty()),
                new RunControl()
        );
        OptimizationRunTracker tracker = OptimizationRunTracker.start(
                UUID.randomUUID(), request.runControl(), childSchedule, childFitness, p -> { });

        LocalSearchContext context = LocalSearchContext.bounded(
                request, new Neighborhood(MONDAY), new Random(42L), tracker, 0);

        HillClimbingLocalImprover improver = new HillClimbingLocalImprover();
        EvaluatedSchedule result = improver.improve(scoredChild, context);

        assertSame(scoredChild, result);
        assertEquals(0L, context.evaluationCount());
    }
}