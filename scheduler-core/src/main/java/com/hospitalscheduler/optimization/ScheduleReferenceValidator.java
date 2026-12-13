package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.*;
import java.util.*;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;

/** Checks scheduling data against canonical problem entities without scoring or imposing feasibility. */
public final class ScheduleReferenceValidator {
    private ScheduleReferenceValidator() { }
    public static void validate(OptimizationProblem problem, List<Appointment> appointments) {
        Map<Long, AppointmentRequest> requests = index(problem.getRequests(), AppointmentRequest::getId);
        Map<Long, Doctor> doctors = index(problem.getDoctors(), Doctor::getId);
        Map<Long, Room> rooms = index(problem.getRooms(), Room::getId);
        for (Appointment appointment : appointments) {
            AppointmentRequest request = requests.get(appointment.getRequest().getId());
            Doctor doctor = doctors.get(appointment.getDoctor().getId());
            Room room = rooms.get(appointment.getRoom().getId());
            if (request == null || doctor == null || room == null) throw new IllegalArgumentException("Assignment references unknown problem entity");
            AppointmentRequest supplied = appointment.getRequest();
            if (supplied.getPatient() == null || supplied.getPatient().getId() != request.getPatient().getId()
                    || !Objects.equals(supplied.getPreferredWindows(), request.getPreferredWindows())
                    || !Objects.equals(supplied.getSpecialty(), request.getSpecialty())
                    || supplied.getDurationMinutes() != request.getDurationMinutes() || supplied.getUrgency() != request.getUrgency()
                    || !sameWindows(supplied.getAvailableSlots(), request.getAvailableSlots())
                    || !supplied.getRequiredEquipment().equals(request.getRequiredEquipment())
                    || !Objects.equals(doctor.getSpecialties(), appointment.getDoctor().getSpecialties())
                    || !sameWindows(doctor.getWorkingHours(), appointment.getDoctor().getWorkingHours())
                    || !sameWindows(doctor.getUnavailableSlots(), appointment.getDoctor().getUnavailableSlots())
                    || !room.getEquipment().equals(appointment.getRoom().getEquipment())) {
                throw new IllegalArgumentException("Assignment references inconsistent problem data");
            }
        }
    }
    private static <T> Map<Long, T> index(List<T> values, ToLongFunction<T> id) {
        return values.stream().collect(Collectors.toMap(id::applyAsLong, value -> value));
    }
    private static boolean sameWindows(List<TimeSlot> first, List<TimeSlot> second) {
        Comparator<TimeSlot> order = Comparator.comparing(TimeSlot::getStart).thenComparing(TimeSlot::getEnd);
        List<TimeSlot> left = first.stream().sorted(order).toList();
        List<TimeSlot> right = second.stream().sorted(order).toList();
        if (left.size() != right.size()) {
            return false;
        }
        for (int index = 0; index < left.size(); index++) {
            if (!left.get(index).getStart().equals(right.get(index).getStart())
                    || !left.get(index).getEnd().equals(right.get(index).getEnd())) {
                return false;
            }
        }
        return true;
    }

}
