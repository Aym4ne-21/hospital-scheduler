package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.AppointmentRequest;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Patient;
import com.hospitalscheduler.model.Room;
import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.model.TimeSlot;
import com.hospitalscheduler.optimization.MoveDescriptor.ChangeDoctor;
import com.hospitalscheduler.optimization.MoveDescriptor.ChangeRoom;
import com.hospitalscheduler.optimization.MoveDescriptor.MoveAppointment;
import com.hospitalscheduler.optimization.MoveDescriptor.SwapAppointments;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MoveDescriptorTest {
    private static final long FIRST_ID = 20;
    private static final long SECOND_ID = 10;
    private static final LocalDateTime START = LocalDateTime.of(2026, 11, 23, 9, 0);
    private static final LocalDateTime SECOND_START = START.plusHours(1);

    private final Doctor doctor = new Doctor(1, "Dr Ali", "Cardiology", List.of(), List.of());
    private final Doctor otherDoctor = new Doctor(2, "Dr Sara", "Neurology", List.of(), List.of());
    private final Room room = new Room(1, "Room A", Set.of());
    private final Room otherRoom = new Room(2, "Room B", Set.of());
    private final AppointmentRequest firstRequest = request(FIRST_ID, 15);
    private final AppointmentRequest secondRequest = request(SECOND_ID, 45);
    private final Appointment first = new Appointment(firstRequest, doctor, room, slot(START, 15));
    private final Appointment second = new Appointment(secondRequest, otherDoctor, otherRoom, slot(SECOND_START, 45));
    private final Schedule schedule = new Schedule(List.of(first, second));
    private final OptimizationProblem problem = new OptimizationProblem(List.of(doctor, otherDoctor),
            List.of(room, otherRoom), List.of(firstRequest, secondRequest));

    @Test
    void movesStartAndReturnsAnImmutableCopyWithOriginalOrder() {
        LocalDateTime newStart = START.plusDays(1);
        Schedule moved = new MoveAppointment(FIRST_ID, newStart).applyTo(schedule, problem, Set.of(SECOND_ID));

        assertNotSame(schedule, moved);
        Appointment updated = moved.getAppointments().get(0);
        assertAssignment(updated, firstRequest, doctor, room, newStart, 15);
        assertSame(second, moved.getAppointments().get(1));
        assertThrows(UnsupportedOperationException.class, () -> moved.getAppointments().set(0, first));
        assertEquals(List.of(first, second), schedule.getAppointments());
        assertAssignment(first, firstRequest, doctor, room, START, 15);
    }

    @Test
    void swapsStartsWhilePreservingEachRequestsDurationResourcesAndPosition() {
        Schedule moved = apply(new SwapAppointments(FIRST_ID, SECOND_ID));

        assertAssignment(moved.getAppointments().get(0), firstRequest, doctor, room, SECOND_START, 15);
        assertAssignment(moved.getAppointments().get(1), secondRequest, otherDoctor, otherRoom, START, 45);
        assertEquals(List.of(first, second), schedule.getAppointments());
    }

    @Test
    void changesDoctorWithoutEvaluatingSpecialtyOrAvailability() {
        Appointment updated = apply(new ChangeDoctor(FIRST_ID, otherDoctor.getId())).getAppointments().get(0);

        assertAssignment(updated, firstRequest, otherDoctor, room, START, 15);
        assertSame(first.getTimeSlot(), updated.getTimeSlot());
    }

    @Test
    void changesOnlyRoom() {
        Appointment updated = apply(new ChangeRoom(FIRST_ID, otherRoom.getId())).getAppointments().get(0);

        assertAssignment(updated, firstRequest, doctor, otherRoom, START, 15);
        assertSame(first.getTimeSlot(), updated.getTimeSlot());
    }

    @ParameterizedTest
    @MethodSource("lockedMoves")
    void rejectsMovesTargetingALock(MoveDescriptor move, long lockedId) {
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> move.applyTo(schedule, problem, Set.of(lockedId)));

        assertEquals("Appointment request is locked: " + lockedId, exception.getMessage());
        assertEquals(List.of(first, second), schedule.getAppointments());
    }

    private static Stream<Arguments> lockedMoves() {
        return Stream.of(
                Arguments.of(new MoveAppointment(FIRST_ID, START.plusHours(1)), FIRST_ID),
                Arguments.of(new ChangeDoctor(FIRST_ID, 2), FIRST_ID),
                Arguments.of(new ChangeRoom(FIRST_ID, 2), FIRST_ID),
                Arguments.of(new SwapAppointments(FIRST_ID, SECOND_ID), FIRST_ID),
                Arguments.of(new SwapAppointments(FIRST_ID, SECOND_ID), SECOND_ID));
    }

    @Test
    void rejectsUnknownScheduledRequestsAndReplacementResources() {
        assertThrows(IllegalArgumentException.class, () -> apply(new MoveAppointment(99, START)));
        assertThrows(IllegalArgumentException.class, () -> apply(new SwapAppointments(FIRST_ID, 99)));
        assertThrows(IllegalArgumentException.class, () -> apply(new ChangeDoctor(FIRST_ID, 99)));
        assertThrows(IllegalArgumentException.class, () -> apply(new ChangeRoom(FIRST_ID, 99)));
    }

    @Test
    void rejectsInvalidMoveParameters() {
        assertThrows(IllegalArgumentException.class, () -> new MoveAppointment(FIRST_ID, null));
        assertThrows(IllegalArgumentException.class, () -> new SwapAppointments(FIRST_ID, FIRST_ID));
        assertThrows(IllegalArgumentException.class, () -> apply(new MoveAppointment(FIRST_ID, LocalDateTime.MAX)));
    }

    @Test
    void rejectsMovingARequestWithNonpositiveDuration() {
        Appointment invalid = new Appointment(request(FIRST_ID, 0), doctor, room, slot(START, 15));
        Schedule candidate = new Schedule(List.of(invalid));
        MoveDescriptor move = new MoveAppointment(FIRST_ID, SECOND_START);

        assertThrows(IllegalArgumentException.class, () -> move.applyTo(candidate, problem, Set.of()));
    }

    private Schedule apply(MoveDescriptor move) {
        return move.applyTo(schedule, problem, Set.of());
    }

    private static AppointmentRequest request(long id, int duration) {
        return new AppointmentRequest(id, new Patient(id, "Patient"), "Cardiology", duration, 1,
                List.of(), Set.of());
    }

    private static TimeSlot slot(LocalDateTime start, int duration) {
        return new TimeSlot(start, start.plusMinutes(duration));
    }

    private static void assertAssignment(Appointment appointment, AppointmentRequest request, Doctor doctor,
                                         Room room, LocalDateTime start, int duration) {
        assertSame(request, appointment.getRequest());
        assertSame(doctor, appointment.getDoctor());
        assertSame(room, appointment.getRoom());
        assertEquals(start, appointment.getTimeSlot().getStart());
        assertEquals(start.plusMinutes(duration), appointment.getTimeSlot().getEnd());
    }
}
