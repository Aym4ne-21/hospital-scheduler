package com.hospitalscheduler.service;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.persistence.CoreModelMapper;
import com.hospitalscheduler.repository.HospitalWeek;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import static com.hospitalscheduler.service.ServiceFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class SchedulingInputsTest {
    private static TimeSlot slot(int start, int end) {
        return new TimeSlot(MONDAY.atStartOfDay().plusMinutes(start), MONDAY.atStartOfDay().plusMinutes(end));
    }
    private static Doctor doctor(long id, String specialty, List<TimeSlot> hours, List<TimeSlot> breaks) {
        return new Doctor(id, "Doctor", specialty, hours, breaks);
    }
    private static Appointment appointment(long id, long patient, Doctor doctor, Room room, TimeSlot time,
                                           String specialty, List<TimeSlot> availability, Set<String> equipment) {
        return new Appointment(new AppointmentRequest(id, new Patient(patient, "Patient"), specialty, 30, 1,
                availability, equipment), doctor, room, time);
    }
    private static OptimizationProblem problem(List<Appointment> appointments) {
        return new OptimizationProblem(appointments.stream().map(Appointment::getDoctor).distinct().toList(),
                appointments.stream().map(Appointment::getRoom).distinct().toList(),
                appointments.stream().map(Appointment::getRequest).toList());
    }
    @Test void rejectsEachLockedMedicalViolationUsingSharedDiagnostics() {
        Doctor d = doctor(1, "cardio", List.of(slot(480, 720)), List.of());
        Room room = new Room(1, "Room", Set.of());
        List<Appointment> invalid = List.of(
                appointment(1, 1, d, room, slot(480, 510), "other", List.of(slot(480, 720)), Set.of()),
                appointment(1, 1, d, room, slot(450, 480), "cardio", List.of(slot(420, 720)), Set.of()),
                appointment(1, 1, doctor(1, "cardio", List.of(slot(480, 720)), List.of(slot(480, 510))),
                        room, slot(480, 510), "cardio", List.of(slot(480, 720)), Set.of()),
                appointment(1, 1, d, room, slot(480, 510), "cardio", List.of(slot(510, 720)), Set.of()),
                appointment(1, 1, d, room, slot(480, 510), "cardio", List.of(slot(480, 720)), Set.of("scanner")));
        List<String> constraints = List.of(DefaultFitnessEvaluator.DOCTOR_SPECIALTY, DefaultFitnessEvaluator.DOCTOR_WORKING_HOURS,
                DefaultFitnessEvaluator.DOCTOR_UNAVAILABILITY, DefaultFitnessEvaluator.PATIENT_AVAILABILITY, DefaultFitnessEvaluator.ROOM_EQUIPMENT);
        for (int i = 0; i < invalid.size(); i++) {
            Schedule schedule = new Schedule(List.of(invalid.get(i)));
            OptimizationProblem p = problem(schedule.getAppointments());
            String constraint = constraints.get(i);
            assertTrue(new DefaultFitnessEvaluator().evaluate(p, schedule).violationDetails().stream()
                    .anyMatch(v -> v.constraintId().equals(constraint)), constraint);
            assertThrows(IllegalArgumentException.class, () -> SchedulingInputs.locks(p, schedule, Set.of(1L)), constraint);
        }
    }
    @Test void rejectsDoctorRoomAndPatientCollisionsIndependently() {
        Doctor d1 = doctor(1, "cardio", List.of(slot(480, 720)), List.of());
        Doctor d2 = doctor(2, "cardio", List.of(slot(480, 720)), List.of());
        Room r1 = new Room(1, "Room", Set.of()), r2 = new Room(2, "Room", Set.of());
        Appointment first = appointment(1, 1, d1, r1, slot(480, 510), "cardio", List.of(slot(480, 720)), Set.of());
        List<Appointment> seconds = List.of(
                appointment(2, 2, d1, r2, slot(480, 510), "cardio", List.of(slot(480, 720)), Set.of()),
                appointment(2, 2, d2, r1, slot(480, 510), "cardio", List.of(slot(480, 720)), Set.of()),
                appointment(2, 1, d2, r2, slot(480, 510), "cardio", List.of(slot(480, 720)), Set.of()));
        for (Appointment second : seconds) {
            Schedule schedule = new Schedule(List.of(first, second));
            assertThrows(IllegalArgumentException.class, () -> SchedulingInputs.locks(problem(schedule.getAppointments()), schedule, Set.of(1L, 2L)));
            assertDoesNotThrow(() -> SchedulingInputs.locks(problem(schedule.getAppointments()), schedule, Set.of(1L)));
        }
    }
    @Test void acceptsEmptyLocksAndTouchingAppointmentsButRejectsUnknownLocks() {
        Doctor d = doctor(1, "cardio", List.of(slot(480, 720)), List.of());
        Room room = new Room(1, "Room", Set.of());
        Schedule schedule = new Schedule(List.of(
                appointment(1, 1, d, room, slot(480, 510), "cardio", List.of(slot(480, 720)), Set.of()),
                appointment(2, 1, d, room, slot(510, 540), "cardio", List.of(slot(480, 720)), Set.of())));
        OptimizationProblem p = problem(schedule.getAppointments());
        assertDoesNotThrow(() -> SchedulingInputs.locks(p, schedule, Set.of()));
        assertDoesNotThrow(() -> SchedulingInputs.locks(p, schedule, Set.of(1L, 2L)));
        assertThrows(IllegalArgumentException.class, () -> SchedulingInputs.locks(p, schedule, Set.of(99L)));
    }
    @Test void mappedIdentityChecksStillRejectDuplicateChangedAndReassignedIds() {
        HospitalWeek week = week();
        OptimizationProblem p = new CoreModelMapper().toProblem(week);
        assertDoesNotThrow(() -> { SchedulingInputs.week(week); SchedulingInputs.mappedIds(week, p); });
        assertThrows(IllegalArgumentException.class, () -> SchedulingInputs.mappedIds(week,
                new OptimizationProblem(List.of(p.getDoctors().get(0), p.getDoctors().get(0)), p.getRooms(), p.getRequests())));
        assertThrows(IllegalArgumentException.class, () -> SchedulingInputs.mappedIds(week,
                new OptimizationProblem(p.getDoctors(), List.of(new Room(99, "Other", Set.of())), p.getRequests())));
        AppointmentRequest r = p.getRequests().get(0);
        AppointmentRequest changed = new AppointmentRequest(r.getId(), new Patient(99, "Other"), r.getSpecialty(),
                r.getDurationMinutes(), r.getUrgency(), r.getAvailableSlots(), r.getRequiredEquipment());
        assertThrows(IllegalArgumentException.class, () -> SchedulingInputs.mappedIds(week,
                new OptimizationProblem(p.getDoctors(), p.getRooms(), List.of(changed, p.getRequests().get(1)))));
    }
    @Test void originalWindowAlignmentIsCheckedEvenWhenMapperWouldDiscardIt() {
        HospitalWeek w = week();
        var outside = new HospitalWeek.Window(w.start().minusSeconds(3601), w.start().minusSeconds(1801));
        var patient = new HospitalWeek.Patient(3, "outside", "Outside", "", List.of(outside), List.of());
        var invalid = new HospitalWeek(w.hospital(), w.startsOn(), w.departments(), w.specialties(), w.doctors(),
                w.roomTypes(), w.equipment(), w.rooms(), List.of(w.patients().get(0), w.patients().get(1), patient), w.requests());
        assertDoesNotThrow(() -> new CoreModelMapper().toProblem(invalid));
        assertThrows(IllegalArgumentException.class, () -> SchedulingInputs.week(invalid));
    }
    @Test void rejectsTransitionWeekEvenWithNoAmbiguousWindowEndpoints() {
        HospitalWeek w = week();
        var transitionWeek = new HospitalWeek(new HospitalWeek.Hospital(1, "hospital", "Hospital", ZoneId.of("Europe/Paris")),
                LocalDate.of(2026, 3, 23), w.departments(), w.specialties(), List.of(), w.roomTypes(), w.equipment(),
                List.of(), List.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> SchedulingInputs.week(transitionWeek));
    }
}
