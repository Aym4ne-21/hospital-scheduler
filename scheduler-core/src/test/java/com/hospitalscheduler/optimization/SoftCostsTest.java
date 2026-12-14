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
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SoftCostsTest {

    private static final LocalDateTime MONDAY = LocalDateTime.of(2026, 11, 16, 0, 0);
    private static final double EPSILON = 1e-6;

    private FitnessEvaluator evaluator;

    private Patient patient1;
    private Patient patient2;

    private Doctor doctorWithBreak;
    private Doctor doctorNoBreak1;
    private Doctor doctorNoBreak2;

    private Room room1;

    @BeforeEach
    void setUp() {
        evaluator = new DefaultFitnessEvaluator();

        patient1 = new Patient(1L, "Alice");
        patient2 = new Patient(2L, "Bob");

        doctorWithBreak = new Doctor(
                10L,
                "Dr. House",
                "Cardiology",
                List.of(slot(8, 0, 12, 0)),
                List.of(slot(10, 0, 10, 30))
        );

        doctorNoBreak1 = new Doctor(
                20L,
                "Dr. Wilson",
                "Cardiology",
                List.of(slot(8, 0, 12, 0)),
                List.of()
        );

        doctorNoBreak2 = new Doctor(
                30L,
                "Dr. Chase",
                "Cardiology",
                List.of(slot(8, 0, 12, 0)),
                List.of()
        );

        room1 = new Room(100L, "Room 101", Set.of("ECG"));
    }

    @Test
    void zeroSoftCostWhenScheduledAtEarliestSlotWithNoGapsAndSingleDoctor() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 3,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );

        OptimizationProblem problem = new OptimizationProblem(
                List.of(doctorNoBreak1),
                List.of(room1),
                List.of(req1)
        );

        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, doctorNoBreak1, room1, slot(8, 0, 8, 30))
        ));

        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);

        assertEquals(0, breakdown.hardViolations());
        assertEquals(0.0, breakdown.softCost(), EPSILON);
    }

    @Test
    void urgentWaitingCostScalesWithUrgencyAndDelayInSlots() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 4,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );

        OptimizationProblem problem = new OptimizationProblem(
                List.of(doctorNoBreak1),
                List.of(room1),
                List.of(req1)
        );

        // 60 minutes delay from 08:00 -> 4 slots of 15 min; urgency 4 * 4 slots = 16.0
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, doctorNoBreak1, room1, slot(9, 0, 9, 30))
        ));

        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);

        assertEquals(0, breakdown.hardViolations());
        assertEquals(16.0, breakdown.softCost(), EPSILON);
    }

    @Test
    void idleGapBetweenAppointmentsExcludesDoctorBreak() {
        // Req1 earliest is 08:00 (delay = 0), Req2 earliest is 11:00 (delay = 0) -> C_wait = 0.0
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 1,
                List.of(slot(8, 0, 8, 30)), Set.of("ECG")
        );
        AppointmentRequest req2 = new AppointmentRequest(
                2L, patient2, "Cardiology", 30, 1,
                List.of(slot(11, 0, 11, 30)), Set.of("ECG")
        );

        OptimizationProblem problem = new OptimizationProblem(
                List.of(doctorWithBreak),
                List.of(room1),
                List.of(req1, req2)
        );

        // Raw gap 08:30 to 11:00 = 150 min; minus 10:00-10:30 break (30 min) = 120 min = 8.0 slots
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, doctorWithBreak, room1, slot(8, 0, 8, 30)),
                new Appointment(req2, doctorWithBreak, room1, slot(11, 0, 11, 30))
        ));

        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);

        assertEquals(0, breakdown.hardViolations());
        assertEquals(8.0, breakdown.softCost(), EPSILON);
    }

    @Test
    void workloadImbalanceMeasuresDeviationFromMeanUtilization() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 60, 1,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );

        OptimizationProblem problem = new OptimizationProblem(
                List.of(doctorNoBreak1, doctorNoBreak2),
                List.of(room1),
                List.of(req1)
        );

        // doctorNoBreak1 works 60 / 240 min = 0.25; doctorNoBreak2 works 0 / 240 min = 0.0
        // Mean = 0.125; sum of absolute deviations = |0.25 - 0.125| + |0.0 - 0.125| = 0.25
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, doctorNoBreak1, room1, slot(8, 0, 9, 0))
        ));

        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);

        assertEquals(0, breakdown.hardViolations());
        assertEquals(0.25, breakdown.softCost(), EPSILON);
    }

    @Test
    void combinedWaitingAndIdleGapMatchesFixtureF10() {
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 4,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );
        AppointmentRequest req2 = new AppointmentRequest(
                2L, patient2, "Cardiology", 30, 1,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );

        OptimizationProblem problem = new OptimizationProblem(
                List.of(doctorWithBreak),
                List.of(room1),
                List.of(req1, req2)
        );

        // C_wait = 4 * (30/15) + 1 * (180/15) = 8.0 + 12.0 = 20.0
        // C_idle = (120 - 30) / 15 = 6.0
        // C_load = 0.0 (single doctor) -> Total S = 26.0
        Schedule schedule = new Schedule(List.of(
                new Appointment(req1, doctorWithBreak, room1, slot(8, 30, 9, 0)),
                new Appointment(req2, doctorWithBreak, room1, slot(11, 0, 11, 30))
        ));

        FitnessBreakdown breakdown = evaluator.evaluate(problem, schedule);

        assertEquals(0, breakdown.hardViolations());
        assertEquals(26.0, breakdown.softCost(), EPSILON);
    }

    @Test
    void scalarEnergyGuaranteesSingleHardViolationExceedsAnyFeasibleSoftCost() {
        DefaultFitnessEvaluator defaultEvaluator = new DefaultFitnessEvaluator();
        AppointmentRequest req1 = new AppointmentRequest(
                1L, patient1, "Cardiology", 30, 5,
                List.of(slot(8, 0, 12, 0)), Set.of("ECG")
        );

        OptimizationProblem problem = new OptimizationProblem(
                List.of(doctorNoBreak1, doctorNoBreak2),
                List.of(room1),
                List.of(req1)
        );

        double maxPossibleFeasibleSoftCost = defaultEvaluator.computeHardPenaltyMultiplier(problem) - 500.0;
        FitnessBreakdown feasibleWithHighSoftCost = new FitnessBreakdown(0, maxPossibleFeasibleSoftCost);
        FitnessBreakdown infeasibleWithZeroSoftCost = new FitnessBreakdown(1, 0.0);

        double feasibleEnergy = defaultEvaluator.computeScalarEnergy(problem, feasibleWithHighSoftCost);
        double infeasibleEnergy = defaultEvaluator.computeScalarEnergy(problem, infeasibleWithZeroSoftCost);

        // Even with zero soft cost, H=1 must have strictly higher energy (worse) than H=0
        assertTrue(infeasibleEnergy > feasibleEnergy);
    }

    private static TimeSlot slot(int startHour, int startMinute, int endHour, int endMinute) {
        return new TimeSlot(
                MONDAY.withHour(startHour).withMinute(startMinute),
                MONDAY.withHour(endHour).withMinute(endMinute)
        );
    }
}
