package com.hospitalscheduler.optimization.hillClimbing;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.AppointmentRequest;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Patient;
import com.hospitalscheduler.model.Room;
import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.model.TimeSlot;
import com.hospitalscheduler.optimization.DefaultFitnessEvaluator;
import com.hospitalscheduler.optimization.MoveDescriptor;
import com.hospitalscheduler.optimization.OptimizationParameters;
import com.hospitalscheduler.optimization.OptimizationProblem;
import com.hospitalscheduler.optimization.OptimizationRequest;
import com.hospitalscheduler.optimization.OptimizationResult;
import com.hospitalscheduler.optimization.RunControl;
import com.hospitalscheduler.optimization.StoppingPolicy;
import com.hospitalscheduler.optimization.StoppingPolicy.StopReason;
import org.junit.jupiter.api.Test;
import com.hospitalscheduler.optimization.CanonicalScheduleSerializer;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.time.LocalDate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HillClimbingOptimizerTest {

    // Tests that Steepest Descent evaluates all neighbors
    // and selects the neighbor with the best fitness.
    // Here, 08:00 is better than 08:30, so 08:00 must be selected.
    @Test
    void steepestDescentChoosesBestNeighborInOneIteration() {
        LocalDateTime earliestStart = LocalDateTime.of(2026, 11, 16, 8, 0);
        LocalDateTime firstNeighborStart = earliestStart.plusMinutes(30);
        LocalDateTime initialStart = earliestStart.plusHours(1);

        // Define the doctor's availability.
        TimeSlot availability = new TimeSlot(earliestStart, earliestStart.plusHours(4));

        Patient patient = new Patient(1L, "Alice");
        Doctor doctor = new Doctor(
                10L, "Dr. Karim", "Cardiology", List.of(availability), List.of());
        Room room = new Room(100L, "Room 101", Set.of("ECG"));
        AppointmentRequest consultation = new AppointmentRequest(
                1L, patient, "Cardiology", 30, 4, List.of(availability), Set.of("ECG"));

        OptimizationProblem problem = new OptimizationProblem(
                List.of(doctor), List.of(room), List.of(consultation));
        Schedule initialSchedule = new Schedule(List.of(new Appointment(
                consultation, doctor, room, new TimeSlot(initialStart, initialStart.plusMinutes(30)))));

        int maxIterations = 1;
        OptimizationRequest request = new OptimizationRequest(
                problem,
                new OptimizationParameters(42L, maxIterations),
                new DefaultFitnessEvaluator(),
                initialSchedule,
                Set.of(),
                new StoppingPolicy(maxIterations, Optional.empty(), OptionalInt.empty()),
                new RunControl()
        );

        HillClimbingOptimizer optimizer = new HillClimbingOptimizer(schedule -> List.of(
                new MoveDescriptor.MoveAppointment(consultation.getId(), firstNeighborStart),
                new MoveDescriptor.MoveAppointment(consultation.getId(), earliestStart)
        ));

        OptimizationResult result = optimizer.optimize(request, progress -> { });

        Appointment bestAppointment = result.bestSchedule().getAppointments().get(0);
        assertEquals(earliestStart, bestAppointment.getTimeSlot().getStart());
        assertEquals(0, result.bestFitness().hardViolations());
        assertEquals(0.0, result.bestFitness().softCost(), 1e-9);
        assertEquals(1, result.completedIterations());
    }


    // Tests that First Improvement stops at the first better neighbor.
    // 08:30 is the first improving move, so 08:00 should not be evaluated,
    // even though it would provide a better fitness.
    @Test
    void firstImprovementSelectsFirstImprovingNeighborInOneIteration() {
        LocalDateTime earliestStart = LocalDateTime.of(2026, 11, 16, 8, 0);
        LocalDateTime firstNeighborStart = earliestStart.plusMinutes(30);
        LocalDateTime initialStart = earliestStart.plusHours(1);

        TimeSlot availability = new TimeSlot(earliestStart, earliestStart.plusHours(4));

        Patient patient = new Patient(1L, "Alice");
        Doctor doctor = new Doctor(
                10L, "Dr. Karim", "Cardiology", List.of(availability), List.of());
        Room room = new Room(100L, "Room 101", Set.of("ECG"));
        AppointmentRequest consultation = new AppointmentRequest(
                1L, patient, "Cardiology", 30, 4, List.of(availability), Set.of("ECG"));

        OptimizationProblem problem = new OptimizationProblem(
                List.of(doctor), List.of(room), List.of(consultation));
        Schedule initialSchedule = new Schedule(List.of(new Appointment(
                consultation, doctor, room, new TimeSlot(initialStart, initialStart.plusMinutes(30)))));

        int maxIterations = 1;
        OptimizationRequest request = new OptimizationRequest(
                problem,
                new OptimizationParameters(42L, maxIterations),
                new DefaultFitnessEvaluator(),
                initialSchedule,
                Set.of(),
                new StoppingPolicy(maxIterations, Optional.empty(), OptionalInt.empty()),
                new RunControl()
        );

        // Order: firstNeighborStart (08:30, better than 09:00), then earliestStart (08:00, even better)
        HillClimbingOptimizer optimizer = new HillClimbingOptimizer(
                HillClimbingOptimizer.SelectionStrategy.FIRST_IMPROVEMENT,
                schedule -> List.of(
                        new MoveDescriptor.MoveAppointment(consultation.getId(), firstNeighborStart),
                        new MoveDescriptor.MoveAppointment(consultation.getId(), earliestStart)
                )
        );

        OptimizationResult result = optimizer.optimize(request, progress -> { });

        Appointment bestAppointment = result.bestSchedule().getAppointments().get(0);
        // First-improvement stops at the first strictly better neighbor (08:30) without evaluating 08:00
        assertEquals(firstNeighborStart, bestAppointment.getTimeSlot().getStart());
        assertEquals(0, result.bestFitness().hardViolations());
        assertEquals(8.0, result.bestFitness().softCost(), 1e-9);
        assertEquals(1, result.completedIterations());
        // 1 initial evaluation + 1 neighbor evaluation = 2
        assertEquals(2L, result.evaluationCount());
    }


    // Tests that the optimizer stops when no neighbor provides a strictly
    // better fitness, identifying the current schedule as a local optimum.
    @Test
    void stopsAtLocalOptimumWhenNoNeighborImprovesCurrentSchedule() {
        LocalDateTime earliestStart = LocalDateTime.of(2026, 11, 16, 8, 0);
        LocalDateTime worseStart = earliestStart.plusMinutes(30);

        TimeSlot availability = new TimeSlot(earliestStart, earliestStart.plusHours(4));

        Patient patient = new Patient(1L, "Alice");
        Doctor doctor = new Doctor(
                10L, "Dr. Karim", "Cardiology", List.of(availability), List.of());
        Room room = new Room(100L, "Room 101", Set.of("ECG"));
        AppointmentRequest consultation = new AppointmentRequest(
                1L, patient, "Cardiology", 30, 4, List.of(availability), Set.of("ECG"));

        OptimizationProblem problem = new OptimizationProblem(
                List.of(doctor), List.of(room), List.of(consultation));
        Schedule initialSchedule = new Schedule(List.of(new Appointment(
                consultation, doctor, room, new TimeSlot(earliestStart, earliestStart.plusMinutes(30)))));

        int maxIterations = 5;
        OptimizationRequest request = new OptimizationRequest(
                problem,
                new OptimizationParameters(42L, maxIterations),
                new DefaultFitnessEvaluator(),
                initialSchedule,
                Set.of(),
                new StoppingPolicy(maxIterations, Optional.empty(), OptionalInt.empty()),
                new RunControl()
        );

        // One neighbor with same score and one with worse score
        HillClimbingOptimizer optimizer = new HillClimbingOptimizer(
                HillClimbingOptimizer.SelectionStrategy.STEEPEST_DESCENT,
                schedule -> List.of(
                        new MoveDescriptor.MoveAppointment(consultation.getId(), earliestStart),
                        new MoveDescriptor.MoveAppointment(consultation.getId(), worseStart)
                )
        );

        OptimizationResult result = optimizer.optimize(request, progress -> { });

        Appointment bestAppointment = result.bestSchedule().getAppointments().get(0);
        assertEquals(earliestStart, bestAppointment.getTimeSlot().getStart());
        assertEquals(StopReason.LOCAL_OPTIMUM, result.stopReason());
        assertEquals(1, result.completedIterations());
    }

    @Test
    void randomRestartEscapesLocalOptimumAndPreservesGlobalBest() {
        LocalDateTime earliestStart = LocalDateTime.of(2026, 11, 16, 8, 0);
        LocalDateTime localOptimumStart = earliestStart.plusMinutes(30);
        LocalDateTime worseStart = earliestStart.plusHours(1);

        TimeSlot availability = new TimeSlot(earliestStart, earliestStart.plusHours(4));

        Patient patient = new Patient(1L, "Alice");
        Doctor doctor = new Doctor(
                10L, "Dr. Karim", "Cardiology", List.of(availability), List.of());
        Room room = new Room(100L, "Room 101", Set.of("ECG"));
        AppointmentRequest consultation = new AppointmentRequest(
                1L, patient, "Cardiology", 30, 4, List.of(availability), Set.of("ECG"));

        OptimizationProblem problem = new OptimizationProblem(
                List.of(doctor), List.of(room), List.of(consultation));

        // Initial schedule is at 08:30 (softCost = 8.0), a local optimum in its own neighborhood
        Schedule initialSchedule = new Schedule(List.of(new Appointment(
                consultation, doctor, room, new TimeSlot(localOptimumStart, localOptimumStart.plusMinutes(30)))));
        Schedule restartSchedule = new Schedule(List.of(new Appointment(
                consultation, doctor, room, new TimeSlot(worseStart, worseStart.plusMinutes(30)))));

        int maxIterations = 5;
        OptimizationRequest request = new OptimizationRequest(
                problem,
                new OptimizationParameters(42L, maxIterations),
                new DefaultFitnessEvaluator(),
                initialSchedule,
                Set.of(),
                new StoppingPolicy(maxIterations, Optional.empty(), OptionalInt.empty()),
                new RunControl()
        );

        // From 08:30 no neighbor improves; from 09:00 (after restart) a neighbor reaches 08:00 (softCost = 0.0)
        HillClimbingOptimizer optimizer = new HillClimbingOptimizer(
                HillClimbingOptimizer.SelectionStrategy.STEEPEST_DESCENT,
                1,
                (req, schedule, checkpoint) -> {
                    LocalDateTime start = schedule.getAppointments().get(0).getTimeSlot().getStart();
                    if (start.equals(localOptimumStart)) {
                        return List.<MoveDescriptor>of(new MoveDescriptor.MoveAppointment(consultation.getId(), worseStart)).iterator();
                    }
                    if (start.equals(worseStart)) {
                        return List.<MoveDescriptor>of(new MoveDescriptor.MoveAppointment(consultation.getId(), earliestStart)).iterator();
                    }
                    return List.<MoveDescriptor>of().iterator();
                },
                (req, random, checkpoint) -> restartSchedule
        );

        OptimizationResult result = optimizer.optimize(request, progress -> { });

        Appointment bestAppointment = result.bestSchedule().getAppointments().get(0);
        assertEquals(earliestStart, bestAppointment.getTimeSlot().getStart());
        assertEquals(0, result.bestFitness().hardViolations());
        assertEquals(0.0, result.bestFitness().softCost(), 1e-9);
    }

    @Test
    void defaultNeighborhoodImprovesHospitalProblemAndPreservesLocks() {
        LocalDateTime start8 = LocalDateTime.of(2026, 11, 16, 8, 0);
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

        // Both appointments collide on doc1 + room1 at 08:00; req1 is locked
        Schedule initialSchedule = new Schedule(List.of(
                new Appointment(req1, doc1, room1, new TimeSlot(start8, start8.plusMinutes(30))),
                new Appointment(req2, doc1, room1, new TimeSlot(start8, start8.plusMinutes(30)))
        ));

        DefaultFitnessEvaluator evaluator = new DefaultFitnessEvaluator();
        int maxIterations = 10;
        OptimizationRequest request = new OptimizationRequest(
                problem,
                new OptimizationParameters(42L, maxIterations),
                evaluator,
                initialSchedule,
                Set.of(1L),
                new StoppingPolicy(maxIterations, Optional.empty(), OptionalInt.empty()),
                new RunControl()
        );

        HillClimbingOptimizer optimizer = new HillClimbingOptimizer(
                LocalDate.of(2026, 11, 16),
                HillClimbingOptimizer.SelectionStrategy.STEEPEST_DESCENT, 1);

        OptimizationResult result = optimizer.optimize(request, progress -> { });

        // Collision resolved (H drops from 2 to 0)
        assertEquals(0, result.bestFitness().hardViolations());
        assertTrue(result.bestFitness().isBetterThan(evaluator.evaluate(problem, initialSchedule)));

        // Locked request 1 must stay on doc1, room1, 08:00-08:30
        Appointment lockedAfter = result.bestSchedule().getAppointments().stream()
                .filter(a -> a.getRequest().getId() == 1L)
                .findFirst()
                .orElseThrow();
        assertEquals(doc1.getId(), lockedAfter.getDoctor().getId());
        assertEquals(room1.getId(), lockedAfter.getRoom().getId());
        assertEquals(start8, lockedAfter.getTimeSlot().getStart());
    }

    @Test
    void sameSeedWithRestartsProducesIdenticalSchedule() {
        LocalDateTime start8 = LocalDateTime.of(2026, 11, 16, 8, 0);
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
        Schedule initialSchedule = new Schedule(List.of(
                new Appointment(req1, doc1, room1, new TimeSlot(start8.plusHours(1), start8.plusMinutes(90))),
                new Appointment(req2, doc1, room1, new TimeSlot(start8.plusHours(1), start8.plusMinutes(90)))
        ));

        int maxIterations = 8;
        OptimizationRequest firstRequest = new OptimizationRequest(
                problem,
                new OptimizationParameters(999L, maxIterations),
                new DefaultFitnessEvaluator(),
                initialSchedule,
                Set.of(),
                new StoppingPolicy(maxIterations, Optional.empty(), OptionalInt.empty()),
                new RunControl()
        );
        OptimizationRequest secondRequest = new OptimizationRequest(
                problem,
                new OptimizationParameters(999L, maxIterations),
                new DefaultFitnessEvaluator(),
                initialSchedule,
                Set.of(),
                new StoppingPolicy(maxIterations, Optional.empty(), OptionalInt.empty()),
                new RunControl()
        );

        HillClimbingOptimizer first = new HillClimbingOptimizer(
                LocalDate.of(2026, 11, 16),
                HillClimbingOptimizer.SelectionStrategy.FIRST_IMPROVEMENT, 2);
        HillClimbingOptimizer second = new HillClimbingOptimizer(
                LocalDate.of(2026, 11, 16),
                HillClimbingOptimizer.SelectionStrategy.FIRST_IMPROVEMENT, 2);

        OptimizationResult firstResult = first.optimize(firstRequest, progress -> { });
        OptimizationResult secondResult = second.optimize(secondRequest, progress -> { });

        assertEquals(
                CanonicalScheduleSerializer.serialize(firstResult.bestSchedule()),
                CanonicalScheduleSerializer.serialize(secondResult.bestSchedule())
        );
        assertEquals(firstResult.bestFitness().hardViolations(), secondResult.bestFitness().hardViolations());
        assertEquals(firstResult.bestFitness().softCost(), secondResult.bestFitness().softCost(), 1e-9);
    }
}