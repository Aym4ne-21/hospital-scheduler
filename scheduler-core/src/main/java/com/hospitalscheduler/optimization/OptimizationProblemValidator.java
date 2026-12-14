package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.AppointmentRequest;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Room;

import java.util.HashSet;
import java.util.Set;

public final class OptimizationProblemValidator {
    private OptimizationProblemValidator() {
    }

    public static void validate(OptimizationProblem problem) {
        if (problem == null) {
            throw new IllegalArgumentException("Optimization problem is required");
        }
        if (!problem.getRequests().isEmpty()) {
            if (problem.getDoctors().isEmpty()) {
                throw new IllegalArgumentException("At least one doctor is required when appointment requests exist");
            }
            if (problem.getRooms().isEmpty()) {
                throw new IllegalArgumentException("At least one room is required when appointment requests exist");
            }
        }

        Set<Long> doctorIds = new HashSet<>();
        for (Doctor doctor : problem.getDoctors()) {
            if (!doctorIds.add(doctor.getId())) {
                throw new IllegalArgumentException("Duplicate doctor ID: " + doctor.getId());
            }
        }

        Set<Long> roomIds = new HashSet<>();
        for (Room room : problem.getRooms()) {
            if (!roomIds.add(room.getId())) {
                throw new IllegalArgumentException("Duplicate room ID: " + room.getId());
            }
        }

        Set<Long> requestIds = new HashSet<>();
        for (AppointmentRequest request : problem.getRequests()) {
            long id = request.getId();
            if (!requestIds.add(id)) {
                throw new IllegalArgumentException("Duplicate appointment request ID: " + id);
            }
            if (request.getDurationMinutes() <= 0) {
                throw new IllegalArgumentException("Appointment request " + id + " must have a positive duration");
            }
            if (request.getPatient() == null) {
                throw new IllegalArgumentException("Appointment request " + id + " must have a patient");
            }
            String specialty = request.getSpecialty();
            if (specialty == null || specialty.isBlank()) {
                throw new IllegalArgumentException("Appointment request " + id + " must have a nonblank specialty");
            }
        }
    }
}
