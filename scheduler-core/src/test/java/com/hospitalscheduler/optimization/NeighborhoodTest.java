package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.*;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class NeighborhoodTest {
    private final LocalDate monday = LocalDate.of(2026, 11, 16);
    private final Doctor doctor = new Doctor(1, "Doctor", "Cardiology", List.of(), List.of());
    private final Room room = new Room(1, "Room", Set.of());
    private Appointment appointment(long id, int hour, int duration) {
        AppointmentRequest r = new AppointmentRequest(id, new Patient(id, "Patient"), "Cardiology",
                duration, 1, List.of(), Set.of());
        return new Appointment(r, doctor, room, new TimeSlot(monday.atTime(hour, 0), monday.atTime(hour, 0).plusMinutes(duration)));
    }
    private OptimizationProblem problem(Schedule s) {
        return new OptimizationProblem(List.of(doctor, new Doctor(2, "Other", "Other", List.of(), List.of())),
                List.of(room, new Room(2, "Other", Set.of())), s.getAppointments().stream().map(Appointment::getRequest).toList());
    }
    @Test void enumeratesAllFourKindsWithoutNoOpsAndPreservesLocksAndDuration() {
        Schedule seed = new Schedule(List.of(appointment(1, 8, 30), appointment(2, 9, 60), appointment(3, 10, 30)));
        OptimizationProblem p = problem(seed);
        Iterator<MoveDescriptor> moves = new Neighborhood(monday).enumerate(p, seed, Set.of(3L), () -> true);
        Set<Class<?>> kinds = new HashSet<>(); int count = 0;
        while (moves.hasNext()) {
            MoveDescriptor move = moves.next(); kinds.add(move.getClass()); count++;
            Schedule changed = move.applyTo(seed, p, Set.of(3L));
            assertTrue(ScheduleCompletenessValidator.isComplete(p, changed));
            assertSame(seed.getAppointments().get(2), changed.getAppointments().get(2));
            assertNotEquals(CanonicalScheduleSerializer.serialize(seed), CanonicalScheduleSerializer.serialize(changed));
            for (Appointment a : changed.getAppointments()) {
                assertEquals(a.getRequest().getDurationMinutes(), java.time.Duration.between(a.getTimeSlot().getStart(), a.getTimeSlot().getEnd()).toMinutes());
                assertFalse(a.getTimeSlot().getEnd().isAfter(monday.plusWeeks(1).atStartOfDay()));
            }
        }
        assertEquals(4, kinds.size());
        assertEquals(1343, count); // 670 + 668 time moves, one swap, four resource changes
    }
    @Test void enumerationIsLazyAndCancellationIsTerminal() {
        Schedule seed = new Schedule(List.of(appointment(1, 8, 30)));
        AtomicInteger checks = new AtomicInteger();
        Iterator<MoveDescriptor> moves = new Neighborhood(monday).enumerate(problem(seed), seed, Set.of(), () -> checks.incrementAndGet() < 3);
        assertEquals(0, checks.get());
        assertTrue(moves.hasNext()); assertTrue(moves.hasNext()); moves.next();
        while (moves.hasNext()) moves.next();
        assertEquals(3, checks.get()); assertFalse(moves.hasNext());
        assertThrows(NoSuchElementException.class, moves::next);
    }
    @Test void seededSamplingAndEnumerationIgnoreInputOrder() {
        Schedule seed = new Schedule(List.of(appointment(2, 9, 30), appointment(1, 8, 30)));
        OptimizationProblem p = problem(seed);
        List<Doctor> doctors = new ArrayList<>(p.getDoctors()); Collections.reverse(doctors);
        Schedule ordered = new Schedule(List.of(seed.getAppointments().get(1), seed.getAppointments().get(0)));
        OptimizationProblem reversed = new OptimizationProblem(doctors, p.getRooms(), ordered.getAppointments().stream().map(Appointment::getRequest).toList());
        Neighborhood n = new Neighborhood(monday);
        List<MoveDescriptor> first = new ArrayList<>(), second = new ArrayList<>();
        n.enumerate(p, seed, Set.of(), () -> true).forEachRemaining(first::add);
        n.enumerate(reversed, ordered, Set.of(), () -> true).forEachRemaining(second::add);
        assertEquals(first, second);
        Random a = new Random(42), b = new Random(42);
        for (int i = 0; i < 20; i++) assertEquals(n.sample(p, seed, Set.of(), a, 10, () -> true),
                n.sample(reversed, ordered, Set.of(), b, 10, () -> true));
    }
    @Test void rejectsMalformedWeekAndUnknownLocksAndBoundsSampling() {
        assertThrows(IllegalArgumentException.class, () -> new Neighborhood(monday.plusDays(1)));
        Schedule seed = new Schedule(List.of(appointment(1, 8, 30)));
        Neighborhood n = new Neighborhood(monday);
        assertThrows(IllegalArgumentException.class, () -> n.enumerate(problem(seed), seed, Set.of(9L), () -> true));
        assertTrue(n.sample(problem(seed), seed, Set.of(1L), new Random(42), 100, () -> true).isEmpty());
        assertTrue(n.sample(problem(seed), seed, Set.of(), new Random(42), 0, () -> true).isEmpty());
        assertTrue(n.sample(problem(seed), seed, Set.of(), new Random(42), 100, () -> false).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> n.sample(problem(seed), seed, Set.of(), new Random(42), -1, () -> true));
    }
    @Test void samplingExhaustsItsAttemptQuotaWhenProposalsAreNoOps() {
        Schedule seed = new Schedule(List.of(appointment(1, 0, 30)));
        AtomicInteger checks = new AtomicInteger();
        Random alwaysZero = new Random(1) { @Override public int nextInt(int bound) { return 0; } };
        assertTrue(new Neighborhood(monday).sample(problem(seed), seed, Set.of(), alwaysZero, 7,
                () -> { checks.incrementAndGet(); return true; }).isEmpty());
        assertEquals(7, checks.get());
    }
    @Test void swapsCannotPushLongConsultationsBeyondTheWeek() {
        Appointment longAppointment = appointment(1, 0, 1440);
        Appointment shortAppointment = appointment(2, 1, 30);
        shortAppointment = new Appointment(shortAppointment.getRequest(), doctor, room,
                new TimeSlot(monday.plusDays(6).atTime(23, 30), monday.plusWeeks(1).atStartOfDay()));
        Schedule seed = new Schedule(List.of(longAppointment, shortAppointment));
        Iterator<MoveDescriptor> moves = new Neighborhood(monday).enumerate(problem(seed), seed, Set.of(), () -> true);
        while (moves.hasNext()) assertFalse(moves.next() instanceof MoveDescriptor.SwapAppointments);
    }
}
