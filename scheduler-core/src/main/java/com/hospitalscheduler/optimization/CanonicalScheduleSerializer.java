package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.Schedule;

import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.stream.Collectors;

public final class CanonicalScheduleSerializer {
    private CanonicalScheduleSerializer() {
    }

    public static String serialize(Schedule schedule) {
        return schedule.getAppointments().stream()
                .sorted(Comparator.comparingLong(appointment -> appointment.getRequest().getId()))
                .map(CanonicalScheduleSerializer::serializeAssignment)
                .collect(Collectors.joining("\n"));
    }

    private static String serializeAssignment(Appointment appointment) {
        var slot = appointment.getTimeSlot();
        return appointment.getRequest().getId() + "," + appointment.getDoctor().getId() + ","
                + appointment.getRoom().getId() + "," + DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(slot.getStart())
                + "," + DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(slot.getEnd());
    }
}
