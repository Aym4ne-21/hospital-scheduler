package com.hospitalscheduler.optimization.greedy;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Deterministic construction on a local civil-time week, independent of persistence and UI. */
public final class GreedyScheduleConstructor {
    private final TimeSlot horizon;

    public GreedyScheduleConstructor(LocalDate weekStart) {
        Objects.requireNonNull(weekStart, "Week start is required");
        if (weekStart.getDayOfWeek() != DayOfWeek.MONDAY) {
            throw new IllegalArgumentException("Week start must be a Monday");
        }
        horizon = new TimeSlot(weekStart.atStartOfDay(), weekStart.plusWeeks(1).atStartOfDay());
    }

    public Schedule construct(OptimizationProblem problem, FitnessEvaluator evaluator) {
        return construct(problem, evaluator, List.of());
    }

    /** Locks need not form a complete schedule. They are retained as the original objects. */
    public Schedule construct(OptimizationProblem problem, FitnessEvaluator evaluator,
                              List<Appointment> lockedAppointments) {
        Objects.requireNonNull(evaluator, "Evaluator is required");
        List<Appointment> snapshot = List.copyOf(lockedAppointments);
        Schedule seed = createSeed(problem, snapshot);
        Set<Long> locks = snapshot.stream().map(a -> a.getRequest().getId()).collect(java.util.stream.Collectors.toSet());
        return construct(problem, evaluator, seed, locks, new Callbacks() { });
    }

    /** Complete structural scaffold; performs no fitness evaluations or constructive search. */
    public Schedule createSeed(OptimizationProblem problem, List<Appointment> lockedAppointments) {
        validateProblem(problem);
        Map<Long, Appointment> locks = new HashMap<>();
        for (Appointment appointment : List.copyOf(lockedAppointments)) {
            validateAppointment(problem, appointment);
            if (locks.put(appointment.getRequest().getId(), appointment) != null) {
                throw new IllegalArgumentException("Duplicate locked request");
            }
        }
        List<Appointment> scaffold = new ArrayList<>();
        for (AppointmentRequest request : orderedRequests(problem)) {
            scaffold.add(locks.containsKey(request.getId()) ? locks.get(request.getId())
                    : preferredFallback(problem, request));
        }
        return new Schedule(scaffold);
    }

    void validateSeed(OptimizationProblem problem, Schedule seed) {
        validateProblem(problem);
        if (!ScheduleCompletenessValidator.isComplete(problem, seed)) {
            throw new IllegalArgumentException("Seed must cover exactly the problem requests");
        }
        for (Appointment appointment : seed.getAppointments()) {
            validateAppointment(problem, appointment);
        }
    }

    interface Callbacks {
        default boolean checkpoint() { return true; }
        default void evaluated(Schedule candidate, FitnessBreakdown fitness) { }
        default void completedPlacement() { }
    }

    /** The return value is construction state; the optimizer independently retains its global best. */
    Schedule construct(OptimizationProblem problem, FitnessEvaluator evaluator, Schedule seed,
                       Set<Long> lockedIds, Callbacks callbacks) {
        Schedule working = seed;
        List<Appointment> placed = new ArrayList<>();
        for (Appointment appointment : seed.getAppointments()) {
            if (lockedIds.contains(appointment.getRequest().getId())) {
                placed.add(appointment);
            }
        }
        List<Doctor> doctors = orderedDoctors(problem);
        List<Room> rooms = orderedRooms(problem);
        for (AppointmentRequest request : orderedRequests(problem)) {
            if (lockedIds.contains(request.getId())) {
                continue;
            }
            if (!callbacks.checkpoint()) {
                return working;
            }
            SearchResult search = search(request, doctors, rooms, placed, callbacks);
            if (search == null) {
                return working;
            }
            List<Appointment> choices = new ArrayList<>();
            if (search.feasible() != null) {
                choices.add(search.feasible());
            } else {
                // At most three full evaluations, independent of the size of the search domain.
                choices.add(find(working, request.getId()));
                addDistinct(choices, search.compatible() != null ? search.compatible()
                        : preferredFallback(problem, request));
                Appointment preferred = preferredFallback(problem, request);
                addDistinct(choices, new Appointment(request, preferred.getDoctor(), preferred.getRoom(),
                        slot(request, horizon.getStart())));
            }
            Schedule selected = null;
            FitnessBreakdown selectedFitness = null;
            for (Appointment choice : choices) {
                if (!callbacks.checkpoint()) {
                    return working;
                }
                Schedule candidate = replace(working, choice);
                FitnessBreakdown fitness = evaluator.evaluate(problem, candidate);
                callbacks.evaluated(candidate, fitness);
                if (selectedFitness == null || fitness.isBetterThan(selectedFitness)) {
                    selected = candidate;
                    selectedFitness = fitness;
                }
                if (!callbacks.checkpoint()) {
                    return working;
                }
            }
            working = Objects.requireNonNull(selected);
            placed.add(find(working, request.getId()));
            callbacks.completedPlacement();
            if (!callbacks.checkpoint()) {
                return working;
            }
        }
        return working;
    }

    private SearchResult search(AppointmentRequest request, List<Doctor> doctors, List<Room> rooms,
                                List<Appointment> placed, Callbacks callbacks) {
        Appointment compatible = null;
        LocalDateTime lastStart = horizon.getEnd().minusMinutes(request.getDurationMinutes());
        for (LocalDateTime start = horizon.getStart(); !start.isAfter(lastStart); start = start.plusMinutes(15)) {
            for (Doctor doctor : doctors) {
                for (Room room : rooms) {
                    if (!callbacks.checkpoint()) {
                        return null;
                    }
                    TimeSlot interval = slot(request, start);
                    if (!Objects.equals(doctor.getSpecialty(), request.getSpecialty())
                            || !doctor.isAvailable(interval)
                            || !room.getEquipment().containsAll(request.getRequiredEquipment())
                            || request.getAvailableSlots().stream().noneMatch(window -> window.contains(interval))) {
                        continue;
                    }
                    Appointment candidate = new Appointment(request, doctor, room, interval);
                    if (compatible == null) {
                        compatible = candidate;
                    }
                    boolean collision = false;
                    for (Appointment existing : placed) {
                        if (!callbacks.checkpoint()) {
                            return null;
                        }
                        if (interval.overlaps(existing.getTimeSlot())
                                && (doctor.getId() == existing.getDoctor().getId()
                                || room.getId() == existing.getRoom().getId()
                                || request.getPatient().getId() == existing.getRequest().getPatient().getId())) {
                            collision = true;
                            break;
                        }
                    }
                    if (!collision) {
                        return new SearchResult(candidate, compatible);
                    }
                }
            }
        }
        return new SearchResult(null, compatible);
    }

    private record SearchResult(Appointment feasible, Appointment compatible) { }

    private Appointment preferredFallback(OptimizationProblem problem, AppointmentRequest request) {
        List<Doctor> doctors = orderedDoctors(problem);
        List<Room> rooms = orderedRooms(problem);
        Doctor doctor = doctors.stream().filter(value -> Objects.equals(value.getSpecialty(), request.getSpecialty()))
                .findFirst().orElse(doctors.get(0));
        Room room = rooms.stream().filter(value -> value.getEquipment().containsAll(request.getRequiredEquipment()))
                .findFirst().orElse(rooms.get(0));
        LocalDateTime start = request.getAvailableSlots().stream()
                .map(window -> window.getStart().isBefore(horizon.getStart()) ? horizon.getStart() : window.getStart())
                .filter(value -> !value.plusMinutes(request.getDurationMinutes()).isAfter(horizon.getEnd()))
                .filter(value -> request.getAvailableSlots().stream().anyMatch(window -> window.contains(slot(request, value))))
                .min(Comparator.naturalOrder()).orElse(horizon.getStart());
        return new Appointment(request, doctor, room, slot(request, start));
    }

    private void validateProblem(OptimizationProblem problem) {
        OptimizationProblemValidator.validate(problem);
        for (AppointmentRequest request : problem.getRequests()) {
            if (request.getDurationMinutes() % 15 != 0 || request.getDurationMinutes() > 7 * 24 * 60) {
                throw new IllegalArgumentException("Duration must fit the week on the 15-minute grid: " + request.getId());
            }
            validateWindows(request.getAvailableSlots());
        }
        for (Doctor doctor : problem.getDoctors()) {
            validateWindows(doctor.getWorkingHours());
            validateWindows(doctor.getUnavailableSlots());
        }
    }

    private static void validateWindows(List<TimeSlot> windows) {
        for (TimeSlot window : windows) {
            if (!aligned(window.getStart()) || !aligned(window.getEnd())) {
                throw new IllegalArgumentException("Interval boundaries must align to the 15-minute grid");
            }
        }
    }

    private static boolean aligned(LocalDateTime value) {
        return value.getMinute() % 15 == 0 && value.getSecond() == 0 && value.getNano() == 0;
    }

    private void validateAppointment(OptimizationProblem problem, Appointment appointment) {
        AppointmentRequest request = problem.getRequests().stream()
                .filter(value -> value.getId() == appointment.getRequest().getId()).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown request"));
        Doctor doctor = problem.getDoctors().stream().filter(value -> value.getId() == appointment.getDoctor().getId())
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown doctor"));
        Room room = problem.getRooms().stream().filter(value -> value.getId() == appointment.getRoom().getId())
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown room"));
        AppointmentRequest supplied = appointment.getRequest();
        if (supplied.getPatient() == null || supplied.getPatient().getId() != request.getPatient().getId()
                || !Objects.equals(supplied.getSpecialty(), request.getSpecialty())
                || supplied.getDurationMinutes() != request.getDurationMinutes() || supplied.getUrgency() != request.getUrgency()
                || !sameWindows(supplied.getAvailableSlots(), request.getAvailableSlots())
                || !supplied.getRequiredEquipment().equals(request.getRequiredEquipment())
                || !Objects.equals(doctor.getSpecialty(), appointment.getDoctor().getSpecialty())
                || !sameWindows(doctor.getWorkingHours(), appointment.getDoctor().getWorkingHours())
                || !sameWindows(doctor.getUnavailableSlots(), appointment.getDoctor().getUnavailableSlots())
                || !room.getEquipment().equals(appointment.getRoom().getEquipment())) {
            throw new IllegalArgumentException("Assignment references inconsistent problem data");
        }
        TimeSlot interval = appointment.getTimeSlot();
        validateWindows(List.of(interval));
        if (!horizon.contains(interval)
                || !interval.getEnd().equals(interval.getStart().plusMinutes(request.getDurationMinutes()))) {
            throw new IllegalArgumentException("Assignment must preserve duration and fit within the selected week");
        }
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

    private static List<AppointmentRequest> orderedRequests(OptimizationProblem problem) {
        return problem.getRequests().stream().sorted(Comparator.comparingInt(AppointmentRequest::getUrgency).reversed()
                .thenComparingLong(AppointmentRequest::getId)).toList();
    }

    private static List<Doctor> orderedDoctors(OptimizationProblem problem) {
        return problem.getDoctors().stream().sorted(Comparator.comparingLong(Doctor::getId)).toList();
    }

    private static List<Room> orderedRooms(OptimizationProblem problem) {
        return problem.getRooms().stream().sorted(Comparator.comparingLong(Room::getId)).toList();
    }

    private static TimeSlot slot(AppointmentRequest request, LocalDateTime start) {
        return new TimeSlot(start, start.plusMinutes(request.getDurationMinutes()));
    }

    private static Appointment find(Schedule schedule, long id) {
        return schedule.getAppointments().stream().filter(value -> value.getRequest().getId() == id).findFirst().orElseThrow();
    }

    private static Schedule replace(Schedule schedule, Appointment replacement) {
        return new Schedule(schedule.getAppointments().stream().map(value ->
                value.getRequest().getId() == replacement.getRequest().getId() ? replacement : value).toList());
    }

    private static void addDistinct(List<Appointment> choices, Appointment candidate) {
        if (choices.stream().noneMatch(value -> value.getDoctor().getId() == candidate.getDoctor().getId()
                && value.getRoom().getId() == candidate.getRoom().getId()
                && value.getTimeSlot().getStart().equals(candidate.getTimeSlot().getStart()))) {
            choices.add(candidate);
        }
    }
}
