package com.hospitalscheduler.optimization.common;

import com.hospitalscheduler.model.*;
import java.util.*;

/** Existing rescheduling displacement rule, shared by reporting and objective scoring. */
public final class ScheduleChanges {
    private ScheduleChanges() { }
    public static Set<Long> changedRequestIds(Schedule previousSchedule, Schedule candidate) {
        Map<Long, Appointment> next = new HashMap<>(); candidate.getAppointments().forEach(a -> next.put(a.getRequest().getId(), a));
        Set<Long> changed = new TreeSet<>();
        for (Appointment old : previousSchedule.getAppointments()) {
            Appointment current = next.get(old.getRequest().getId());
            if (current == null) throw new IllegalArgumentException("Removing existing requests is not supported: " + old.getRequest().getId());
            if (old.getDoctor().getId() != current.getDoctor().getId() || old.getRoom().getId() != current.getRoom().getId()
                    || !old.getTimeSlot().getStart().equals(current.getTimeSlot().getStart())) changed.add(old.getRequest().getId());
        }
        return Collections.unmodifiableSet(changed);
    }
}
