package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.AppointmentRequest;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Room;
import com.hospitalscheduler.model.TimeSlot;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Generates the valid doctor, room and time choices for one request. */
public final class AssignmentDomains {
    private static final int SLOT_MINUTES = 15;

    private AssignmentDomains() { }

    public static List<Appointment> build(AppointmentRequest request, List<Doctor> doctors, List<Room> rooms) {
        int duration = request.getDurationMinutes();
        if (duration <= 0 || duration % SLOT_MINUTES != 0) {
            throw new IllegalArgumentException("Duration must be a positive multiple of 15 minutes");
        }

        // Sort start times and remove duplicates from overlapping windows.
        Set<LocalDateTime> starts = new TreeSet<>();
        for (TimeSlot window : request.getAvailableSlots()) {
            if (!onGrid(window.getStart()) || !onGrid(window.getEnd())) {
                throw new IllegalArgumentException("Availability must align to the 15-minute grid");
            }
            LocalDateTime lastStart = window.getEnd().minusMinutes(duration);
            for (LocalDateTime start = window.getStart(); !start.isAfter(lastStart);
                 start = start.plusMinutes(SLOT_MINUTES)) {
                starts.add(start);
            }
        }

        List<Appointment> options = new ArrayList<>();
        for (LocalDateTime start : starts) {
            TimeSlot slot = new TimeSlot(start, start.plusMinutes(duration));
            for (Doctor doctor : doctors) {
                if (!request.getSpecialty().equals(doctor.getSpecialty()) || !doctor.isAvailable(slot)) {
                    continue;
                }
                for (Room room : rooms) {
                    if (room.getEquipment().containsAll(request.getRequiredEquipment())) {
                        options.add(new Appointment(request, doctor, room, slot));
                    }
                }
            }
        }
        return options;
    }

    private static boolean onGrid(LocalDateTime time) {
        return time.getMinute() % SLOT_MINUTES == 0 && time.getSecond() == 0 && time.getNano() == 0;
    }
}
