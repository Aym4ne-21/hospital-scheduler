package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.AppointmentRequest;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Patient;
import com.hospitalscheduler.model.Room;
import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.model.TimeSlot;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class CanonicalScheduleSerializerTest {
    private static final LocalDateTime START = LocalDateTime.of(2026, 11, 23, 9, 0);

    @Test
    void emitsExactAssignmentFieldsInNumericRequestOrder() {
        Appointment first = appointment(10, 3, 8, START);
        Appointment second = appointment(2, 7, 4, START.plusHours(1).plusNanos(1));
        String expected = "2,7,4,2026-11-23T10:00:00.000000001,2026-11-23T10:15:00.000000001\n"
                + "10,3,8,2026-11-23T09:00:00,2026-11-23T09:15:00";

        assertEquals(expected, serialize(first, second));
        assertEquals(expected, serialize(second, first));
    }

    @Test
    void changingAnAssignmentChangesTheRepresentation() {
        Appointment original = appointment(1, 3, 8, START);
        Appointment changed = appointment(1, 3, 9, START);

        assertNotEquals(serialize(original), serialize(changed));
    }

    @Test
    void emptyScheduleSerializesToAnEmptyString() {
        assertEquals("", serialize());
    }

    private static String serialize(Appointment... appointments) {
        return CanonicalScheduleSerializer.serialize(new Schedule(List.of(appointments)));
    }

    private static Appointment appointment(long requestId, long doctorId, long roomId, LocalDateTime start) {
        var request = new AppointmentRequest(requestId, new Patient(requestId, "Patient"), "Cardiology", 15, 1,
                List.of(), Set.of());
        var doctor = new Doctor(doctorId, "Doctor", "Cardiology", List.of(), List.of());
        var room = new Room(roomId, "Room", Set.of());
        return new Appointment(request, doctor, room, new TimeSlot(start, start.plusMinutes(15)));
    }
}
