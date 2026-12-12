package com.hospitalscheduler.optimization.branchandbound;

import com.hospitalscheduler.optimization.*;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.AppointmentRequest;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Room;
import com.hospitalscheduler.model.TimeSlot;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** Generates valid doctor, room and time choices for every request in a problem. */
public final class AssignmentDomains {
    private static final int SLOT_MINUTES = 15;

    private AssignmentDomains() { }

    /**
     * Maps every request ID to its domain, including empty domains, in problem request order.
     * Includes only appointments fully contained in [monday, monday + 1 week).
     */
    public static Map<Long, List<Appointment>> build(OptimizationProblem problem, LocalDate monday) {
        Objects.requireNonNull(monday, "Week start is required");
        if (monday.getDayOfWeek() != DayOfWeek.MONDAY) {
            throw new IllegalArgumentException("Week start must be a Monday");
        }
        OptimizationProblemValidator.validate(problem);
        LocalDateTime weekStart = monday.atStartOfDay();
        LocalDateTime weekEnd = monday.plusWeeks(1).atStartOfDay();
        Map<Long, List<Appointment>> domains = new LinkedHashMap<>();
        for (AppointmentRequest request : problem.getRequests()) {
            domains.put(request.getId(), buildDomain(request, problem.getDoctors(), problem.getRooms(),
                    weekStart, weekEnd));
        }
        return domains;
    }

    private static List<Appointment> buildDomain(AppointmentRequest request, List<Doctor> doctors, List<Room> rooms,
                                                LocalDateTime weekStart, LocalDateTime weekEnd) {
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
            LocalDateTime firstStart = window.getStart().isBefore(weekStart) ? weekStart : window.getStart();
            LocalDateTime end = window.getEnd().isAfter(weekEnd) ? weekEnd : window.getEnd();
            LocalDateTime lastStart = end.minusMinutes(duration);
            for (LocalDateTime start = firstStart; !start.isAfter(lastStart);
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
