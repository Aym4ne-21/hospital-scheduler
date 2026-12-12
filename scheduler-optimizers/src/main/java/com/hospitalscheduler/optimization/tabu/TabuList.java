package com.hospitalscheduler.optimization.tabu;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.FitnessBreakdown;
import com.hospitalscheduler.optimization.MoveDescriptor;
import java.util.HashMap;
import java.util.Map;

/** Remembers inverse moves through the next tenure neighborhood scans. Local to one run. */
final class TabuList {
    private final int tenure;
    private final Map<MoveDescriptor, Long> expiresAt = new HashMap<>();

    TabuList(int tenure) {
        this.tenure = tenure;
    }

    void remember(MoveDescriptor inverse, int iteration) {
        expiresAt.put(inverse, (long) iteration + tenure + 1);
    }

    void expire(int iteration) {
        expiresAt.values().removeIf(expiry -> expiry <= iteration);
    }

    void clear() {
        expiresAt.clear();
    }

    boolean contains(MoveDescriptor move, int iteration) {
        return expiresAt.getOrDefault(move, 0L) > iteration;
    }

    boolean allows(MoveDescriptor move, int iteration, boolean aspiration,
                   FitnessBreakdown candidate, FitnessBreakdown best) {
        return !contains(move, iteration) || aspiration && candidate.isBetterThan(best);
    }

    static MoveDescriptor inverse(MoveDescriptor move, Schedule before) {
        if (move instanceof MoveDescriptor.SwapAppointments) return move;
        long id;
        if (move instanceof MoveDescriptor.MoveAppointment time) id = time.requestId();
        else if (move instanceof MoveDescriptor.ChangeDoctor doctor) id = doctor.requestId();
        else id = ((MoveDescriptor.ChangeRoom) move).requestId();
        Appointment original = before.getAppointments().stream()
                .filter(a -> a.getRequest().getId() == id).findFirst().orElseThrow();
        if (move instanceof MoveDescriptor.MoveAppointment) {
            return new MoveDescriptor.MoveAppointment(id, original.getTimeSlot().getStart());
        }
        if (move instanceof MoveDescriptor.ChangeDoctor) {
            return new MoveDescriptor.ChangeDoctor(id, original.getDoctor().getId());
        }
        return new MoveDescriptor.ChangeRoom(id, original.getRoom().getId());
    }
}
