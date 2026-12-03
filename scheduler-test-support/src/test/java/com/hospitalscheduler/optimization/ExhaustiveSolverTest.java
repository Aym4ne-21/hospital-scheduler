package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.*;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ExhaustiveSolverTest {
    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 30);

    @Test
    void limitsEnumerationToTheSelectedWeekIncludingCrossingWindows() {
        TimeSlot startWindow = new TimeSlot(MONDAY.minusDays(1).atTime(23, 45), MONDAY.atTime(0, 30));
        TimeSlot endWindow = new TimeSlot(MONDAY.plusDays(6).atTime(23, 30),
                MONDAY.plusWeeks(1).atTime(0, 15));
        OptimizationProblem problem = problem(startWindow, endWindow);
        int[] evaluated = {0};
        ExhaustiveSolver.Result result = ExhaustiveSolver.solve(problem, (p, schedule) -> {
            evaluated[0]++;
            for (Appointment appointment : schedule.getAppointments()) {
                assertFalse(appointment.getTimeSlot().getStart().isBefore(MONDAY.atStartOfDay()));
                assertFalse(appointment.getTimeSlot().getEnd().isAfter(MONDAY.plusWeeks(1).atStartOfDay()));
            }
            return new FitnessBreakdown(0, 0);
        }, MONDAY).orElseThrow();

        assertEquals(1, evaluated[0]);
        assertEquals(MONDAY.atStartOfDay(), result.schedule().getAppointments().get(0).getTimeSlot().getStart());
        assertEquals(MONDAY.plusWeeks(1).atStartOfDay(), result.schedule().getAppointments().get(1).getTimeSlot().getEnd());
    }

    @Test
    void returnsEmptyWhenARequestHasOnlyAvailabilityOutsideTheWeek() {
        TimeSlot previousWeek = new TimeSlot(MONDAY.minusDays(1).atTime(9, 0),
                MONDAY.minusDays(1).atTime(10, 0));
        assertTrue(ExhaustiveSolver.solve(problem(previousWeek, previousWeek),
                new DefaultFitnessEvaluator(), MONDAY).isEmpty());
        TimeSlot nextWeek = new TimeSlot(MONDAY.plusWeeks(1).atStartOfDay(),
                MONDAY.plusWeeks(1).atTime(1, 0));
        assertTrue(ExhaustiveSolver.solve(problem(nextWeek, nextWeek),
                new DefaultFitnessEvaluator(), MONDAY).isEmpty());
    }

    @Test
    void requiresAnExplicitMonday() {
        TimeSlot window = new TimeSlot(MONDAY.atTime(9, 0), MONDAY.atTime(10, 0));
        OptimizationProblem problem = problem(window, window);
        assertThrows(IllegalArgumentException.class, () -> ExhaustiveSolver.solve(
                problem, new DefaultFitnessEvaluator(), MONDAY.plusDays(1)));
        assertThrows(NullPointerException.class, () -> ExhaustiveSolver.solve(
                problem, new DefaultFitnessEvaluator(), null));
    }

    private static OptimizationProblem problem(TimeSlot first, TimeSlot second) {
        Doctor doctor = new Doctor(1, "Doctor", "Cardiology", List.of(first, second), List.of());
        Room room = new Room(1, "Room", Set.of());
        AppointmentRequest a = new AppointmentRequest(1, new Patient(1, "A"), "Cardiology",
                30, 1, List.of(first), Set.of());
        AppointmentRequest b = new AppointmentRequest(2, new Patient(2, "B"), "Cardiology",
                30, 1, List.of(second), Set.of());
        return new OptimizationProblem(List.of(doctor), List.of(room), List.of(a, b));
    }
}
