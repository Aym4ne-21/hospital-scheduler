package com.hospitalscheduler.service;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.persistence.CoreModelMapper;
import com.hospitalscheduler.repository.HospitalWeek;
import java.time.*;
import java.util.*;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;

/** Validation at the application boundary, before mapper clipping or engine execution. */
final class SchedulingInputs {
    static void week(HospitalWeek week) {
        if (week.hospital().id() <= 0) throw new IllegalArgumentException("Save and reload hospital data before optimization");
        ids(week.doctors(), HospitalWeek.Doctor::id); ids(week.rooms(), HospitalWeek.Room::id);
        ids(week.patients(), HospitalWeek.Patient::id); ids(week.requests(), HospitalWeek.Request::id);
        ZoneId zone = week.hospital().timeZone();
        var transition = zone.getRules().nextTransition(week.start().minusNanos(1));
        if (transition != null && transition.getInstant().isBefore(week.end()))
            throw new IllegalArgumentException("Weeks containing a zone transition require an explicit time policy");
        week.doctors().forEach(d -> {
            d.availability().forEach(w -> window(w, zone));
            d.absences().forEach(a -> window(a.window(), zone)); d.breaks().forEach(b -> window(b.window(), zone));
        });
        week.patients().forEach(p -> p.availability().forEach(w -> window(w, zone)));
        week.requests().forEach(r -> r.availability().forEach(w -> window(w, zone)));
    }
    static void mappedIds(HospitalWeek week, OptimizationProblem p) {
        OptimizationProblemValidator.validate(p);
        if (!idSet(week.doctors(), HospitalWeek.Doctor::id).equals(idSet(p.getDoctors(), Doctor::getId))
                || !idSet(week.rooms(), HospitalWeek.Room::id).equals(idSet(p.getRooms(), Room::getId))
                || !idSet(week.requests().stream().filter(r -> r.status() == HospitalWeek.RequestStatus.OPEN).toList(), HospitalWeek.Request::id)
                        .equals(idSet(p.getRequests(), AppointmentRequest::getId)))
            throw new IllegalArgumentException("Mapper must preserve persisted entity IDs");
        Map<String, Long> patientIds = new HashMap<>(); week.patients().forEach(patient -> patientIds.put(patient.code(), patient.id()));
        Map<Long, Long> requestPatients = new HashMap<>();
        week.requests().forEach(r -> requestPatients.put(r.id(), patientIds.get(r.patientCode())));
        for (AppointmentRequest r : p.getRequests()) {
            if (!Objects.equals(requestPatients.get(r.getId()), r.getPatient().getId())) throw new IllegalArgumentException("Mapper changed patient identity");
        }
    }
    static Schedule canonical(Schedule schedule, OptimizationProblem p) {
        if (!ScheduleCompletenessValidator.isComplete(p, schedule)) throw new IllegalArgumentException("Saved schedule must cover the current problem exactly");
        return canonicalReferences(schedule, p);
    }
    /** Remaps a surviving subset without treating newly added requests as missing. */
    static Schedule canonicalReferences(Schedule schedule, OptimizationProblem p) {
        Map<Long, AppointmentRequest> requests = new HashMap<>(); p.getRequests().forEach(r -> requests.put(r.getId(), r));
        Map<Long, Doctor> doctors = new HashMap<>(); p.getDoctors().forEach(d -> doctors.put(d.getId(), d));
        Map<Long, Room> rooms = new HashMap<>(); p.getRooms().forEach(r -> rooms.put(r.getId(), r));
        List<Appointment> result = new ArrayList<>();
        for (Appointment a : schedule.getAppointments()) {
            Doctor d = doctors.get(a.getDoctor().getId()); Room r = rooms.get(a.getRoom().getId());
            if (!requests.containsKey(a.getRequest().getId()) || d == null || r == null)
                throw new IllegalArgumentException("Current timetable references a removed request or resource: " + a.getRequest().getId());
            result.add(new Appointment(requests.get(a.getRequest().getId()), d, r, a.getTimeSlot()));
        }
        return new Schedule(result);
    }
    /** Application policy: immutable assignments must already be medically feasible. */
    static void locks(OptimizationProblem problem, Schedule schedule, Set<Long> locks) {
        List<Appointment> selected = schedule.getAppointments().stream().filter(a -> locks.contains(a.getRequest().getId())).toList();
        if (selected.size() != locks.size()) throw new IllegalArgumentException("Unknown locked request");
        // Excluding unlocked requests avoids false missing-request violations and repairable collisions.
        OptimizationProblem lockedProblem = new OptimizationProblem(problem.getDoctors(), problem.getRooms(),
                selected.stream().map(Appointment::getRequest).toList());
        FitnessBreakdown fitness = new DefaultFitnessEvaluator().evaluate(lockedProblem, new Schedule(selected));
        if (fitness.hardViolations() != 0) throw new IllegalArgumentException("Locked appointments violate hard constraints: " + fitness.violationDetails());
    }
    static void unchangedLocks(Schedule original, Schedule candidate, Set<Long> locks) {
        Map<Long, Appointment> baseline = new HashMap<>(); original.getAppointments().forEach(a -> baseline.put(a.getRequest().getId(), a));
        Set<Long> seen = new HashSet<>();
        for (Appointment a : candidate.getAppointments()) {
            if (!locks.contains(a.getRequest().getId())) continue;
            Appointment old = baseline.get(a.getRequest().getId());
            if (old == null || a.getDoctor().getId() != old.getDoctor().getId() || a.getRoom().getId() != old.getRoom().getId()
                    || !a.getTimeSlot().getStart().equals(old.getTimeSlot().getStart())
                    || !a.getTimeSlot().getEnd().equals(old.getTimeSlot().getEnd())) throw new IllegalArgumentException("Result changes a locked assignment");
            seen.add(a.getRequest().getId());
        }
        if (!seen.containsAll(locks)) throw new IllegalArgumentException("Result omits a locked assignment");
    }
    private static <T> Set<Long> idSet(List<T> values, ToLongFunction<T> id) {
        return values.stream().map(id::applyAsLong).collect(Collectors.toSet());
    }
    private static <T> Set<Long> ids(List<T> values, ToLongFunction<T> id) {
        Set<Long> result = new HashSet<>();
        for (T value : values) if (id.applyAsLong(value) <= 0 || !result.add(id.applyAsLong(value)))
            throw new IllegalArgumentException("Save and reload data with unique positive IDs before optimization");
        return result;
    }
    private static void window(HospitalWeek.Window window, ZoneId zone) {
        for (Instant instant : List.of(window.startsAt(), window.endsAt())) {
            LocalDateTime time = CoreModelMapper.toLocal(instant, zone);
            if (!QuarterHourGrid.isAligned(time))
                throw new IllegalArgumentException("Window boundaries must align to 15 minutes before clipping");
        }
    }
    private SchedulingInputs() { }
}
