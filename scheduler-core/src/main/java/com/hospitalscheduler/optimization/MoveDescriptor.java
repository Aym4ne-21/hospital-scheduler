package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Room;
import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.model.TimeSlot;

import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public sealed interface MoveDescriptor permits MoveDescriptor.MoveAppointment, MoveDescriptor.SwapAppointments,
        MoveDescriptor.ChangeDoctor, MoveDescriptor.ChangeRoom {

    record MoveAppointment(long requestId, LocalDateTime newStart) implements MoveDescriptor {
        public MoveAppointment {
            if (newStart == null) {
                throw new IllegalArgumentException("New appointment start is required");
            }
        }
    }

    record SwapAppointments(long firstRequestId, long secondRequestId) implements MoveDescriptor {
        public SwapAppointments {
            if (firstRequestId == secondRequestId) {
                throw new IllegalArgumentException("A swap requires two different request IDs");
            }
        }
    }

    record ChangeDoctor(long requestId, long doctorId) implements MoveDescriptor {
    }

    record ChangeRoom(long requestId, long roomId) implements MoveDescriptor {
    }

    /** Applies a structural change using the caller's lock set. Fitness is evaluated separately. */
    default Schedule applyTo(Schedule schedule, OptimizationProblem problem, Set<Long> lockedRequestIds) {
        if (schedule == null || problem == null || lockedRequestIds == null) {
            throw new IllegalArgumentException("Schedule, optimization problem and locked request IDs are required");
        }

        List<Appointment> appointments = new ArrayList<>(schedule.getAppointments());
        if (this instanceof MoveAppointment move) {
            int index = unlockedIndex(appointments, lockedRequestIds, move.requestId());
            appointments.set(index, atStart(appointments.get(index), move.newStart()));
        } else if (this instanceof SwapAppointments swap) {
            int firstIndex = unlockedIndex(appointments, lockedRequestIds, swap.firstRequestId());
            int secondIndex = unlockedIndex(appointments, lockedRequestIds, swap.secondRequestId());
            Appointment first = appointments.get(firstIndex);
            Appointment second = appointments.get(secondIndex);
            appointments.set(firstIndex, atStart(first, second.getTimeSlot().getStart()));
            appointments.set(secondIndex, atStart(second, first.getTimeSlot().getStart()));
        } else if (this instanceof ChangeDoctor change) {
            int index = unlockedIndex(appointments, lockedRequestIds, change.requestId());
            Appointment original = appointments.get(index);
            Doctor doctor = problem.getDoctors().stream()
                    .filter(candidate -> candidate.getId() == change.doctorId())
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown doctor ID: " + change.doctorId()));
            appointments.set(index, new Appointment(original.getRequest(), doctor,
                    original.getRoom(), original.getTimeSlot()));
        } else if (this instanceof ChangeRoom change) {
            int index = unlockedIndex(appointments, lockedRequestIds, change.requestId());
            Appointment original = appointments.get(index);
            Room room = problem.getRooms().stream()
                    .filter(candidate -> candidate.getId() == change.roomId())
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown room ID: " + change.roomId()));
            appointments.set(index, new Appointment(original.getRequest(), original.getDoctor(),
                    room, original.getTimeSlot()));
        }
        return new Schedule(appointments);
    }

    private static int unlockedIndex(List<Appointment> appointments, Set<Long> lockedRequestIds, long requestId) {
        for (int index = 0; index < appointments.size(); index++) {
            if (appointments.get(index).getRequest().getId() == requestId) {
                if (lockedRequestIds.contains(requestId)) {
                    throw new IllegalArgumentException("Appointment request is locked: " + requestId);
                }
                return index;
            }
        }
        throw new IllegalArgumentException("No scheduled appointment for request ID: " + requestId);
    }

    private static Appointment atStart(Appointment original, LocalDateTime start) {
        int duration = original.getRequest().getDurationMinutes();
        long requestId = original.getRequest().getId();
        if (duration <= 0) {
            throw new IllegalArgumentException("Appointment request must have a positive duration: " + requestId);
        }

        LocalDateTime end;
        try {
            end = start.plusMinutes(duration);
        } catch (DateTimeException exception) {
            throw new IllegalArgumentException("Appointment end is out of range for request ID: " + requestId, exception);
        }
        return new Appointment(original.getRequest(), original.getDoctor(), original.getRoom(), new TimeSlot(start, end));
    }
}
