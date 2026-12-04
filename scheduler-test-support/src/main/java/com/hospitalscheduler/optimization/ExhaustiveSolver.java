package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.AppointmentRequest;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Room;
import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.model.TimeSlot;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Test reference for 2–4 requests. Tries every combination without pruning. */
public final class ExhaustiveSolver {
    private static final int SLOT_MINUTES = 15;

    private ExhaustiveSolver() { }

    public record Result(Schedule schedule, FitnessBreakdown fitness) { }

    /** Searches only appointments fully contained in the week starting on monday. */
    public static Optional<Result> solve(OptimizationProblem problem, FitnessEvaluator evaluator, LocalDate monday) {
        Objects.requireNonNull(monday, "Week start is required");
        if (monday.getDayOfWeek() != DayOfWeek.MONDAY) {
            throw new IllegalArgumentException("Week start must be a Monday");
        }
        OptimizationProblemValidator.validate(problem);
        Objects.requireNonNull(evaluator);
        int count = problem.getRequests().size();
        if (count < 2 || count > 4) {
            throw new IllegalArgumentException("The reference solver is only for 2–4 requests");
        }
        for (AppointmentRequest request : problem.getRequests()) {
            if (request.getDurationMinutes() % SLOT_MINUTES != 0) {
                throw new IllegalArgumentException("Duration must be a multiple of 15 minutes");
            }
            for (TimeSlot window : request.getAvailableSlots()) {
                if (!onGrid(window.getStart()) || !onGrid(window.getEnd())) {
                    throw new IllegalArgumentException("Availability must align to the 15-minute grid");
                }
            }
        }
        return Optional.ofNullable(search(problem, evaluator, monday.atStartOfDay(),
                monday.plusWeeks(1).atStartOfDay(), 0, new ArrayList<>(), null));
    }

    private static Result search(OptimizationProblem problem, FitnessEvaluator evaluator,
                                 LocalDateTime weekStart, LocalDateTime weekEnd, int index,
                                 List<Appointment> appointments, Result best) {
        if (index == problem.getRequests().size()) {
            Schedule schedule = new Schedule(appointments);
            FitnessBreakdown fitness = evaluator.evaluate(problem, schedule);
            if (fitness.hardViolations() == 0 && (best == null || fitness.isBetterThan(best.fitness()))) {
                return new Result(schedule, fitness);
            }
            return best;
        }

        AppointmentRequest request = problem.getRequests().get(index);
        for (TimeSlot window : request.getAvailableSlots()) {
            LocalDateTime firstStart = window.getStart().isBefore(weekStart) ? weekStart : window.getStart();
            LocalDateTime end = window.getEnd().isAfter(weekEnd) ? weekEnd : window.getEnd();
            LocalDateTime lastStart = end.minusMinutes(request.getDurationMinutes());
            for (LocalDateTime start = firstStart; !start.isAfter(lastStart);
                 start = start.plusMinutes(SLOT_MINUTES)) {
                TimeSlot slot = new TimeSlot(start, start.plusMinutes(request.getDurationMinutes()));
                for (Doctor doctor : problem.getDoctors()) {
                    for (Room room : problem.getRooms()) {
                        appointments.add(new Appointment(request, doctor, room, slot));
                        best = search(problem, evaluator, weekStart, weekEnd, index + 1, appointments, best);
                        appointments.remove(appointments.size() - 1);
                    }
                }
            }
        }
        return best;
    }

    private static boolean onGrid(LocalDateTime time) {
        return time.getMinute() % SLOT_MINUTES == 0 && time.getSecond() == 0 && time.getNano() == 0;
    }
}
