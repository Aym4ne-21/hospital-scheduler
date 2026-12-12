package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.*;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Same six requests as datasets/exact-reference-6.json. Default weights give a proved optimum of (0,22). */
public final class SixRequestReference {
    public static final LocalDate MONDAY = LocalDate.of(2026, 11, 30);
    public static final FitnessBreakdown OPTIMUM = new FitnessBreakdown(0, 22);

    private SixRequestReference() { }

    public static OptimizationProblem problem() {
        TimeSlot window = new TimeSlot(MONDAY.atTime(9, 0), MONDAY.atTime(10, 30));
        List<AppointmentRequest> requests = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            requests.add(new AppointmentRequest(i + 1, new Patient(i + 1, "Patient " + (i + 1)),
                    "CARDIOLOGY", 15, 3 - i / 2, List.of(window), Set.of()));
        }
        return new OptimizationProblem(List.of(new Doctor(1, "Reference doctor", "CARDIOLOGY", List.of(window), List.of())),
                List.of(new Room(1, "Reference room", Set.of())), requests);
    }

    /** Feasible but deliberately reversed urgency order, with score (0,38). */
    public static Schedule initialSchedule(OptimizationProblem problem) {
        List<Appointment> appointments = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            var start = MONDAY.atTime(9, 0).plusMinutes((5L - i) * 15);
            appointments.add(new Appointment(problem.getRequests().get(i), problem.getDoctors().get(0),
                    problem.getRooms().get(0), new TimeSlot(start, start.plusMinutes(15))));
        }
        return new Schedule(appointments);
    }
}
