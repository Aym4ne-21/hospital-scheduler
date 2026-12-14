package com.hospitalscheduler.optimization.config;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import java.time.*;
import java.util.*;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;

/** Persisted local-civil-time reference and frozen bound for stability-integer.v1. */
public record StabilityObjective(long sourceVersionId, String sourceCode, LocalDate monday,
                                 long softBound, List<Reference> reference, String type) {
    public StabilityObjective(long sourceVersionId, String sourceCode, LocalDate monday, long softBound, List<Reference> reference) {
        this(sourceVersionId, sourceCode, monday, softBound, reference, "stability-integer.v1");
    }

    public static final long MAX_EXACT = (1L << 53) - 1;
    public record Reference(long requestId, long doctorId, long roomId, LocalDateTime start) {
        public Reference {
            if (requestId <= 0 || doctorId <= 0 || roomId <= 0) throw new IllegalArgumentException("Reference IDs must be positive");
            Objects.requireNonNull(start);
        }
    }
    public StabilityObjective {
        if (!Set.of("stability-integer.v1", "stability-normalized.v1").contains(type))
            throw new IllegalArgumentException("Unsupported stability objective");
        if (sourceVersionId <= 0 || Objects.requireNonNull(sourceCode).isBlank()) throw new IllegalArgumentException("Stored source identity is required");
        com.hospitalscheduler.repository.HospitalWeek.requireMonday(monday);
        if (softBound < 0 || softBound >= MAX_EXACT) throw new IllegalArgumentException("Stability bound exceeds exact integer range");
        reference = reference.stream().sorted(Comparator.comparingLong(Reference::requestId)).toList();
        Set<Long> ids = new HashSet<>();
        for (Reference r : reference) {
            if (!ids.add(r.requestId()) || !QuarterHourGrid.isAligned(r.start()) || r.start().isBefore(monday.atStartOfDay())
                    || !r.start().isBefore(monday.plusWeeks(1).atStartOfDay())) throw new IllegalArgumentException("Invalid stability reference");
        }
        try {
            if (Math.addExact(Math.multiplyExact(reference.size(), softBound + 1), softBound) > MAX_EXACT)
                throw new IllegalArgumentException("Encoded stability cost exceeds exact double integer range");
        } catch (ArithmeticException overflow) { throw new IllegalArgumentException("Stability encoding overflows", overflow); }
    }
    public Schedule schedule(OptimizationProblem problem) {
        var requests = index(problem.getRequests(), AppointmentRequest::getId);
        var doctors = index(problem.getDoctors(), Doctor::getId); var rooms = index(problem.getRooms(), Room::getId);
        List<Appointment> appointments = new ArrayList<>();
        for (Reference r : reference) {
            var q = requests.get(r.requestId()); var d = doctors.get(r.doctorId()); var room = rooms.get(r.roomId());
            if (q == null || d == null || room == null) throw new IllegalArgumentException("Stability reference entity no longer exists");
            appointments.add(new Appointment(q, d, room, new TimeSlot(r.start(), r.start().plusMinutes(q.getDurationMinutes()))));
        }
        return new Schedule(appointments);
    }
    private static <T> Map<Long, T> index(List<T> values, ToLongFunction<T> id) {
        return values.stream().collect(Collectors.toMap(id::applyAsLong, value -> value));
    }
}
