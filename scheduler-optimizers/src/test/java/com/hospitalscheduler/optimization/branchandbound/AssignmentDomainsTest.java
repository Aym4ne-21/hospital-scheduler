package com.hospitalscheduler.optimization.branchandbound;

import com.hospitalscheduler.optimization.*;

import com.hospitalscheduler.model.*;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AssignmentDomainsTest {
    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 30);
    private static final TimeSlot WIDE_WINDOW = new TimeSlot(
            MONDAY.minusDays(1).atTime(23, 30), MONDAY.plusWeeks(1).atTime(0, 30));
    private static final Doctor DOCTOR = new Doctor(1, "Doctor", "Cardiology",
            List.of(WIDE_WINDOW), List.of());
    private static final Room ROOM = new Room(1, "Room", Set.of());

    @Test
    void clipsCrossingWindowsAndKeepsAppointmentsEntirelyInsideTheSelectedWeek() {
        List<Appointment> options = AssignmentDomains.build(problem(request(WIDE_WINDOW)), MONDAY).get(1L);

        assertEquals(671, options.size());
        assertEquals(MONDAY.atStartOfDay(), options.get(0).getTimeSlot().getStart());
        assertEquals(MONDAY.plusWeeks(1).atStartOfDay(), options.get(670).getTimeSlot().getEnd());
    }

    @Test
    void excludesAvailabilityOutsideTheSelectedWeek() {
        TimeSlot previousWeek = new TimeSlot(MONDAY.minusDays(1).atTime(9, 0),
                MONDAY.minusDays(1).atTime(10, 0));
        assertTrue(AssignmentDomains.build(problem(request(previousWeek)), MONDAY).get(1L).isEmpty());
        TimeSlot nextWeek = new TimeSlot(MONDAY.plusWeeks(1).atStartOfDay(),
                MONDAY.plusWeeks(1).atTime(1, 0));
        assertTrue(AssignmentDomains.build(problem(request(nextWeek)), MONDAY).get(1L).isEmpty());
    }

    @Test
    void requiresAnExplicitMonday() {
        OptimizationProblem problem = problem(request(WIDE_WINDOW));
        assertThrows(IllegalArgumentException.class, () -> AssignmentDomains.build(problem, MONDAY.plusDays(1)));
        assertThrows(NullPointerException.class, () -> AssignmentDomains.build(problem, null));
    }

    @Test
    void mapsEveryRequestIdToItsOwnDomainIncludingEmptyDomains() {
        TimeSlot window = new TimeSlot(MONDAY.atTime(9, 0), MONDAY.atTime(10, 0));
        AppointmentRequest first = new AppointmentRequest(20, new Patient(1, "First"), "Cardiology",
                30, 1, List.of(window, window), Set.of());
        AppointmentRequest second = new AppointmentRequest(10, new Patient(2, "Second"), "Cardiology",
                60, 1, List.of(window), Set.of());
        AppointmentRequest incompatible = new AppointmentRequest(30, new Patient(3, "Third"), "Cardiology",
                30, 1, List.of(window), Set.of("ECG"));

        Map<Long, List<Appointment>> domains = AssignmentDomains.build(problem(first, second, incompatible), MONDAY);

        assertEquals(List.of(20L, 10L, 30L), List.copyOf(domains.keySet()));
        assertEquals(3, domains.get(20L).size());
        assertEquals(1, domains.get(10L).size());
        assertTrue(domains.get(30L).isEmpty());
        for (Appointment option : domains.get(20L)) {
            assertSame(first, option.getRequest());
            assertSame(DOCTOR, option.getDoctor());
            assertSame(ROOM, option.getRoom());
        }
        assertSame(second, domains.get(10L).get(0).getRequest());
    }

    @Test
    void returnsAnEmptyMapForAnEmptyProblem() {
        assertTrue(AssignmentDomains.build(new OptimizationProblem(List.of(), List.of(), List.of()),
                MONDAY).isEmpty());
    }

    @Test
    void rejectsDuplicateRequestIdsInsteadOfOverwritingDomains() {
        AppointmentRequest request = request(WIDE_WINDOW);
        assertThrows(IllegalArgumentException.class, () -> AssignmentDomains.build(problem(request, request), MONDAY));
    }

    private static OptimizationProblem problem(AppointmentRequest... requests) {
        return new OptimizationProblem(List.of(DOCTOR), List.of(ROOM), List.of(requests));
    }

    private static AppointmentRequest request(TimeSlot window) {
        return new AppointmentRequest(1, new Patient(1, "Patient"), "Cardiology",
                30, 1, List.of(window), Set.of());
    }
}
