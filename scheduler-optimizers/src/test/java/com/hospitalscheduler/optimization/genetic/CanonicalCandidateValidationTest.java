package com.hospitalscheduler.optimization.genetic;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.hospitalscheduler.optimization.genetic.GeneticTestInputs.*;
import static org.junit.jupiter.api.Assertions.*;

class CanonicalCandidateValidationTest {
    @Test void changedCanonicalDataIsRejectedBeforeScoringOrTrackerRecording() {
        AtomicInteger calls = new AtomicInteger();
        var r = request((p, schedule) -> { calls.incrementAndGet(); return new FitnessBreakdown(1, 10); }, 10, Set.of(1L), new RunControl());
        var h = harness(r, new Random(42), 100);
        Appointment a = GeneticOperators.ordered(r.initialSchedule()).get(0);
        AppointmentRequest q = a.getRequest();
        List<Appointment> invalid = List.of(
                new Appointment(new AppointmentRequest(q.getId(), new Patient(99, "Changed"), q.getSpecialty(), q.getDurationMinutes(),
                        q.getUrgency(), q.getAvailableSlots(), q.getRequiredEquipment()), a.getDoctor(), a.getRoom(), a.getTimeSlot()),
                new Appointment(new AppointmentRequest(q.getId(), q.getPatient(), q.getSpecialty(), q.getDurationMinutes(),
                        q.getUrgency(), q.getAvailableSlots(), Set.of("changed")), a.getDoctor(), a.getRoom(), a.getTimeSlot()),
                new Appointment(q, new Doctor(a.getDoctor().getId(), "Doctor", a.getDoctor().getSpecialty(), List.of(), List.of()), a.getRoom(), a.getTimeSlot()),
                new Appointment(q, a.getDoctor(), new Room(a.getRoom().getId(), "Room", Set.of("changed")), a.getTimeSlot()));
        for (Appointment replacement : invalid) {
            List<Appointment> appointments = new ArrayList<>(r.initialSchedule().getAppointments());
            appointments.removeIf(value -> value.getRequest().getId() == q.getId()); appointments.add(replacement);
            assertThrows(IllegalArgumentException.class, () -> h.context().evaluate(new Schedule(appointments)));
            assertEquals(1, calls.get()); assertEquals(0, h.context().evaluationCount());
        }
        var result = h.tracker().finish(OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND, StoppingPolicy.StopReason.COMPLETED);
        assertEquals(1, result.evaluationCount()); assertSame(r.initialSchedule(), result.bestSchedule());
        assertEquals(h.initial().fitness(), result.bestFitness());
    }
}
