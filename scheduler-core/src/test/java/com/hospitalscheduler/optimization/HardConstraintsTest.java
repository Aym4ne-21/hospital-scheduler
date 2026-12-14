package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class HardConstraintsTest {
    private static final LocalDateTime MONDAY = LocalDateTime.of(2026, 11, 16, 0, 0);

    private FitnessEvaluator evaluator;

    private Patient patient1;
    private Patient patient2;
    private Patient patient3;

    private Doctor cardioDoctor1;
    private Doctor cardioDoctor2;
    private Doctor dermaDoctor;

    private Room fullRoom1;
    private Room basicRoom2;
    private Room fullRoom3;

    @BeforeEach
    void setUp() {
        evaluator = new DefaultFitnessEvaluator();
        patient1 = new Patient(1L, "Alice");
        patient2 = new Patient(2L, "Bob");
        patient3 = new Patient(3L, "Charlie");
        cardioDoctor1 = new Doctor(
                10L,
                "Dr. House",
                "Cardiology",
                List.of(slot(8, 0, 12, 0)),
                List.of(slot(10, 0, 10, 30))
        );
        cardioDoctor2 = new Doctor(
                20L,
                "Dr. Wilson",
                "Cardiology",
                List.of(slot(8, 0, 12, 0)),
                List.of()
        );
        dermaDoctor = new Doctor(
                30L,
                "Dr. Cuddy",
                "Dermatology",
                List.of(slot(8, 0, 12, 0)),
                List.of()
        );
        fullRoom1 = new Room(100L, "Room 101", Set.of("ECG", "ULTRASOUND"));
        basicRoom2 = new Room(200L, "Room 102", Set.of("ECG"));
        fullRoom3 = new Room(300L, "Room 103", Set.of("ECG", "ULTRASOUND"));
    }

    @Test
    void validScheduleHasZeroHardViolations() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 2,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        AppointmentRequest req2 = new AppointmentRequest(
                2L, patient2, "Cardiology", 30, 1,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        OptimizationProblem problem = new OptimizationProblem(
                List.of(cardioDoctor1, cardioDoctor2),
                List.of(fullRoom1, basicRoom2),
                List.of(req1, req2)
        );
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, cardioDoctor1, fullRoom1, slot(8, 0, 8, 30)),
                new Appointment(req2, cardioDoctor2, basicRoom2, slot(8, 0, 8, 30))
        ));
        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);
        assertEquals(0, breakdown.hardViolations());
    }

    @Test
    void adjacentAppointmentsOnSameDoctorAndRoomDoNotCollide() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 2,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        AppointmentRequest req2 = new AppointmentRequest(
                2L, patient2, "Cardiology", 30, 1,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        OptimizationProblem problem = new OptimizationProblem(
                List.of(cardioDoctor1),
                List.of(fullRoom1),
                List.of(req1, req2)
        );
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, cardioDoctor1, fullRoom1, slot(8, 0, 8, 30)),
                new Appointment(req2, cardioDoctor1, fullRoom1, slot(8, 30, 9, 0))
        ));
        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);
        assertEquals(0, breakdown.hardViolations());
    }

    @Test
    void overlappingAppointmentsOnSameDoctorCountAsOnePairViolation() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 2,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        AppointmentRequest req2 = new AppointmentRequest(
                2L, patient2, "Cardiology", 30, 1,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        OptimizationProblem problem = new OptimizationProblem(
                List.of(cardioDoctor1),
                List.of(fullRoom1, basicRoom2),
                List.of(req1, req2)
        );
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, cardioDoctor1, fullRoom1, slot(8, 0, 8, 30)),
                new Appointment(req2, cardioDoctor1, basicRoom2, slot(8, 15, 8, 45))
        ));
        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);
        assertEquals(1, breakdown.hardViolations());
    }

    @Test
    void threeMutuallyOverlappingAppointmentsOnSameDoctorCountAsThreePairs() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 1,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        AppointmentRequest req2 = new AppointmentRequest(
                2L, patient2, "Cardiology", 30, 1,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        AppointmentRequest req3 = new AppointmentRequest(
                3L, patient3, "Cardiology", 30, 1,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        OptimizationProblem problem = new OptimizationProblem(
                List.of(cardioDoctor1),
                List.of(fullRoom1, basicRoom2, fullRoom3),
                List.of(req1, req2, req3)
        );
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, cardioDoctor1, fullRoom1, slot(8, 0, 8, 30)),
                new Appointment(req2, cardioDoctor1, basicRoom2, slot(8, 0, 8, 30)),
                new Appointment(req3, cardioDoctor1, fullRoom3, slot(8, 0, 8, 30))
        ));
        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);
        assertEquals(3, breakdown.hardViolations());
    }
    @Test
    void overlappingAppointmentsInSameRoomCountAsOnePairViolation() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 2,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        AppointmentRequest req2 = new AppointmentRequest(
                2L, patient2, "Cardiology", 30, 1,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        OptimizationProblem problem = new OptimizationProblem(
                List.of(cardioDoctor1, cardioDoctor2),
                List.of(fullRoom1),
                List.of(req1, req2)
        );
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, cardioDoctor1, fullRoom1, slot(8, 0, 8, 30)),
                new Appointment(req2, cardioDoctor2, fullRoom1, slot(8, 15, 8, 45))
        ));
        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);
        assertEquals(1, breakdown.hardViolations());
    }
    @Test
    void overlappingAppointmentsForSamePatientCountAsOnePairViolation() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 2,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        AppointmentRequest req2 = new AppointmentRequest(
                2L, patient1, "Cardiology", 30, 1,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        OptimizationProblem problem = new OptimizationProblem(
                List.of(cardioDoctor1, cardioDoctor2),
                List.of(fullRoom1, basicRoom2),
                List.of(req1, req2)
        );
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, cardioDoctor1, fullRoom1, slot(8, 0, 8, 30)),
                new Appointment(req2, cardioDoctor2, basicRoom2, slot(8, 15, 8, 45))
        ));
        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);
        assertEquals(1, breakdown.hardViolations());
    }
    @Test
    void appointmentOutsidePatientAvailabilityCountsAsOneViolation() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 2,
                List.of(slot(9, 0, 12, 0)), Set.of("ECG")
        );
        OptimizationProblem problem = new OptimizationProblem(
                List.of(cardioDoctor1),
                List.of(fullRoom1),
                List.of(req1)
        );
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, cardioDoctor1, fullRoom1, slot(8, 0, 8, 30))
        ));
        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);
        assertEquals(1, breakdown.hardViolations());
    }
    @Test
    void doctorSpecialtyMismatchCountsAsOneViolation() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 2,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        OptimizationProblem problem = new OptimizationProblem(
                List.of(dermaDoctor),
                List.of(fullRoom1),
                List.of(req1)
        );
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, dermaDoctor, fullRoom1, slot(8, 0, 8, 30))
        ));
        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);
        assertEquals(1, breakdown.hardViolations());
    }
    @Test
    void appointmentOutsideDoctorWorkingHoursCountsAsOneViolation() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 2,
                List.of(slot(8, 0, 15, 0)), Set.of("ECG")
        );
        OptimizationProblem problem = new OptimizationProblem(
                List.of(cardioDoctor1),
                List.of(fullRoom1),
                List.of(req1)
        );
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, cardioDoctor1, fullRoom1, slot(13, 0, 13, 30))
        ));
        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);
        assertEquals(1, breakdown.hardViolations());
    }
    @Test
    void appointmentOverlappingDoctorBreakCountsAsOneViolation() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 2,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        OptimizationProblem problem = new OptimizationProblem(
                List.of(cardioDoctor1),
                List.of(fullRoom1),
                List.of(req1)
        );
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, cardioDoctor1, fullRoom1, slot(9, 45, 10, 15))
        ));
        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);
        assertEquals(1, breakdown.hardViolations());
    }
    @Test
    void appointmentDurationMismatchCountsAsOneViolation() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 2,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        OptimizationProblem problem = new OptimizationProblem(
                List.of(cardioDoctor1),
                List.of(fullRoom1),
                List.of(req1)
        );
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, cardioDoctor1, fullRoom1, slot(8, 0, 8, 45))
        ));
        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);
        assertEquals(1, breakdown.hardViolations());
    }
    @Test
    void missingRequiredRoomEquipmentCountsAsOneViolation() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 2,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG", "ULTRASOUND")
        );
        OptimizationProblem problem = new OptimizationProblem(
                List.of(cardioDoctor1),
                List.of(basicRoom2),
                List.of(req1)
        );
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, cardioDoctor1, basicRoom2, slot(8, 0, 8, 30))
        ));
        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);
        assertEquals(1, breakdown.hardViolations());
    }
    @Test
    void missingRequestInScheduleCountsAsOneViolation() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 2,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        AppointmentRequest req2 = new AppointmentRequest(
                2L, patient2, "Cardiology", 30, 1,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        OptimizationProblem problem = new OptimizationProblem(
                List.of(cardioDoctor1, cardioDoctor2),
                List.of(fullRoom1, basicRoom2),
                List.of(req1, req2)
        );
        Schedule incompleteSchedule = new Schedule(List.of(
                new Appointment(req1, cardioDoctor1, fullRoom1, slot(8, 0, 8, 30))
        ));
        FitnessBreakdown breakdown = evaluator.evaluate(problem, incompleteSchedule);
        assertEquals(1, breakdown.hardViolations());
    }

    // Verifies that a doctor collision is correctly recorded with its constraint ID, count, and affected request IDs.
    @Test
    void populatesViolationDetailsWithConstraintIdCountAndAffectedRequestIds() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 2,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        AppointmentRequest req2 = new AppointmentRequest(
                2L, patient2, "Cardiology", 30, 1,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        OptimizationProblem problem = new OptimizationProblem(
                List.of(cardioDoctor1),
                List.of(fullRoom1, basicRoom2),
                List.of(req1, req2)
        );
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, cardioDoctor1, fullRoom1, slot(8, 0, 8, 30)),
                new Appointment(req2, cardioDoctor1, basicRoom2, slot(8, 15, 8, 45))
        ));

        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);

        assertEquals(1, breakdown.hardViolations());
        assertEquals(1, breakdown.violationDetails().size());

        FitnessBreakdown.ViolationDetail detail = breakdown.violationDetails().get(0);
        assertEquals(DefaultFitnessEvaluator.DOCTOR_COLLISION, detail.constraintId());
        assertEquals(1, detail.count());
        assertEquals(Set.of(1L, 2L), detail.requestIds());
    }

    private static TimeSlot slot(int startHour, int startMinute, int endHour, int endMinute) {
        return new TimeSlot(
                MONDAY.withHour(startHour).withMinute(startMinute),
                MONDAY.withHour(endHour).withMinute(endMinute)
        );
    }
}
