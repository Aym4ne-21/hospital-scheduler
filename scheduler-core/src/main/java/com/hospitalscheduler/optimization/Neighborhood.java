package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.*;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.random.RandomGenerator;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Structural weekly moves. Medical feasibility is determined by the shared evaluator. */
public final class Neighborhood {
    private final LocalDateTime start;
    private final LocalDateTime end;

    public Neighborhood(LocalDate monday) {
        Objects.requireNonNull(monday);
        if (monday.getDayOfWeek() != DayOfWeek.MONDAY) throw new IllegalArgumentException("Week must start on Monday");
        start = monday.atStartOfDay();
        end = monday.plusWeeks(1).atStartOfDay();
    }

    public Iterator<MoveDescriptor> enumerate(OptimizationProblem problem, Schedule schedule,
                                             Set<Long> lockedRequestIds, BooleanSupplier checkpoint) {
        Inputs inputs = inputs(problem, schedule, lockedRequestIds);
        Objects.requireNonNull(checkpoint);
        Iterator<MoveDescriptor> raw = inputs.appointments().stream().flatMap(a -> moves(a, inputs)).iterator();
        return new Iterator<>() {
            private MoveDescriptor ready;
            private boolean stopped;
            @Override public boolean hasNext() {
                if (ready != null) return true;
                while (!stopped) {
                    if (!checkpoint.getAsBoolean() || !raw.hasNext()) { stopped = true; return false; }
                    MoveDescriptor candidate = raw.next();
                    if (useful(candidate, inputs)) { ready = candidate; return true; }
                }
                return false;
            }
            @Override public MoveDescriptor next() {
                if (!hasNext()) throw new NoSuchElementException();
                MoveDescriptor result = ready; ready = null; return result;
            }
        };
    }

    public Optional<MoveDescriptor> sample(OptimizationProblem problem, Schedule schedule,
                                          Set<Long> lockedRequestIds, RandomGenerator random,
                                          int maxAttempts, BooleanSupplier checkpoint) {
        if (maxAttempts < 0) throw new IllegalArgumentException("Attempts must be nonnegative");
        Inputs inputs = inputs(problem, schedule, lockedRequestIds);
        Objects.requireNonNull(random); Objects.requireNonNull(checkpoint);
        if (inputs.appointments().isEmpty()) return Optional.empty();
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            if (!checkpoint.getAsBoolean()) return Optional.empty();
            Appointment a = inputs.appointments().get(random.nextInt(inputs.appointments().size()));
            long id = a.getRequest().getId();
            MoveDescriptor candidate;
            switch (random.nextInt(4)) {
                case 0 -> candidate = new MoveDescriptor.MoveAppointment(id, start.plusMinutes(15L * random.nextInt(startCount(a))));
                case 1 -> {
                    if (inputs.appointments().size() < 2) continue;
                    Appointment b = inputs.appointments().get(random.nextInt(inputs.appointments().size()));
                    if (b == a) continue;
                    candidate = new MoveDescriptor.SwapAppointments(Math.min(id, b.getRequest().getId()), Math.max(id, b.getRequest().getId()));
                }
                case 2 -> candidate = new MoveDescriptor.ChangeDoctor(id, inputs.doctors().get(random.nextInt(inputs.doctors().size())).getId());
                default -> candidate = new MoveDescriptor.ChangeRoom(id, inputs.rooms().get(random.nextInt(inputs.rooms().size())).getId());
            }
            if (useful(candidate, inputs)) return Optional.of(candidate);
        }
        return Optional.empty();
    }

    private Stream<MoveDescriptor> moves(Appointment a, Inputs inputs) {
        long id = a.getRequest().getId();
        Stream<MoveDescriptor> times = IntStream.range(0, startCount(a))
                .mapToObj(i -> new MoveDescriptor.MoveAppointment(id, start.plusMinutes(15L * i)));
        Stream<MoveDescriptor> swaps = inputs.appointments().stream().filter(b -> b.getRequest().getId() > id)
                .map(b -> new MoveDescriptor.SwapAppointments(id, b.getRequest().getId()));
        Stream<MoveDescriptor> doctors = inputs.doctors().stream().map(d -> new MoveDescriptor.ChangeDoctor(id, d.getId()));
        Stream<MoveDescriptor> rooms = inputs.rooms().stream().map(r -> new MoveDescriptor.ChangeRoom(id, r.getId()));
        return Stream.concat(Stream.concat(times, swaps), Stream.concat(doctors, rooms));
    }

    private int startCount(Appointment a) { return 673 - a.getRequest().getDurationMinutes() / 15; }

    private boolean useful(MoveDescriptor move, Inputs inputs) {
        if (move instanceof MoveDescriptor.MoveAppointment m) return !inputs.byId().get(m.requestId()).getTimeSlot().getStart().equals(m.newStart());
        if (move instanceof MoveDescriptor.ChangeDoctor m) return inputs.byId().get(m.requestId()).getDoctor().getId() != m.doctorId();
        if (move instanceof MoveDescriptor.ChangeRoom m) return inputs.byId().get(m.requestId()).getRoom().getId() != m.roomId();
        MoveDescriptor.SwapAppointments m = (MoveDescriptor.SwapAppointments) move;
        Appointment a = inputs.byId().get(m.firstRequestId()), b = inputs.byId().get(m.secondRequestId());
        return !a.getTimeSlot().getStart().equals(b.getTimeSlot().getStart())
                && !b.getTimeSlot().getStart().plusMinutes(a.getRequest().getDurationMinutes()).isAfter(end)
                && !a.getTimeSlot().getStart().plusMinutes(b.getRequest().getDurationMinutes()).isAfter(end);
    }

    private Inputs inputs(OptimizationProblem problem, Schedule schedule, Set<Long> locks) {
        OptimizationProblemValidator.validate(problem);
        Objects.requireNonNull(locks);
        if (!ScheduleCompletenessValidator.isComplete(problem, schedule)) throw new IllegalArgumentException("Complete schedule required");
        Map<Long, Appointment> byId = new HashMap<>();
        Map<Long, AppointmentRequest> requests = new HashMap<>();
        problem.getRequests().forEach(r -> requests.put(r.getId(), r));
        Set<Long> doctors = new HashSet<>(), rooms = new HashSet<>();
        problem.getDoctors().forEach(d -> doctors.add(d.getId())); problem.getRooms().forEach(r -> rooms.add(r.getId()));
        for (Appointment a : schedule.getAppointments()) {
            int duration = requests.get(a.getRequest().getId()).getDurationMinutes();
            TimeSlot slot = a.getTimeSlot();
            if (duration <= 0 || duration % 15 != 0 || duration > 10080
                    || a.getRequest().getDurationMinutes() != duration || !doctors.contains(a.getDoctor().getId()) || !rooms.contains(a.getRoom().getId())
                    || slot.getStart().isBefore(start) || slot.getEnd().isAfter(end)
                    || slot.getStart().getMinute() % 15 != 0 || slot.getStart().getSecond() != 0 || slot.getStart().getNano() != 0
                    || !slot.getEnd().equals(slot.getStart().plusMinutes(duration))) throw new IllegalArgumentException("Assignment must preserve references, duration and weekly grid");
            byId.put(a.getRequest().getId(), a);
        }
        if (!byId.keySet().containsAll(locks)) throw new IllegalArgumentException("Unknown locked request");
        return new Inputs(schedule.getAppointments().stream().filter(a -> !locks.contains(a.getRequest().getId()))
                .sorted(Comparator.comparingLong(a -> a.getRequest().getId())).toList(),
                problem.getDoctors().stream().sorted(Comparator.comparingLong(Doctor::getId)).toList(),
                problem.getRooms().stream().sorted(Comparator.comparingLong(Room::getId)).toList(), Map.copyOf(byId));
    }

    private record Inputs(List<Appointment> appointments, List<Doctor> doctors, List<Room> rooms, Map<Long, Appointment> byId) { }
}
