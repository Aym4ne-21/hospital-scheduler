package com.hospitalscheduler.service;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.persistence.CoreModelMapper;
import com.hospitalscheduler.repository.HospitalWeek;
import java.time.*;
import java.util.*;
import java.util.function.ToLongFunction;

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
        if (!ids(week.doctors(), HospitalWeek.Doctor::id).equals(ids(p.getDoctors(), Doctor::getId))
                || !ids(week.rooms(), HospitalWeek.Room::id).equals(ids(p.getRooms(), Room::getId))
                || !ids(week.requests().stream().filter(r -> r.status() == HospitalWeek.RequestStatus.OPEN).toList(), HospitalWeek.Request::id)
                        .equals(ids(p.getRequests(), AppointmentRequest::getId)))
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
        Map<Long, AppointmentRequest> requests = new HashMap<>(); p.getRequests().forEach(r -> requests.put(r.getId(), r));
        Map<Long, Doctor> doctors = new HashMap<>(); p.getDoctors().forEach(d -> doctors.put(d.getId(), d));
        Map<Long, Room> rooms = new HashMap<>(); p.getRooms().forEach(r -> rooms.put(r.getId(), r));
        List<Appointment> result = new ArrayList<>();
        for (Appointment a : schedule.getAppointments()) {
            Doctor d = doctors.get(a.getDoctor().getId()); Room r = rooms.get(a.getRoom().getId());
            if (d == null || r == null) throw new IllegalArgumentException("Saved schedule references a missing resource");
            result.add(new Appointment(requests.get(a.getRequest().getId()), d, r, a.getTimeSlot()));
        }
        return new Schedule(result);
    }
    static void locks(Schedule schedule, Set<Long> locks) {
        List<Appointment> selected = schedule.getAppointments().stream().filter(a -> locks.contains(a.getRequest().getId())).toList();
        if (selected.size() != locks.size()) throw new IllegalArgumentException("Unknown locked request");
        for (int i = 0; i < selected.size(); i++) {
            Appointment a = selected.get(i); AppointmentRequest r = a.getRequest();
            if (!a.getDoctor().isAvailable(a.getTimeSlot()) || !Objects.equals(r.getSpecialty(), a.getDoctor().getSpecialty())
                    || !a.getRoom().getEquipment().containsAll(r.getRequiredEquipment())
                    || r.getAvailableSlots().stream().noneMatch(w -> w.contains(a.getTimeSlot())))
                throw new IllegalArgumentException("Locked request is medically incompatible: " + r.getId());
            for (int j = 0; j < i; j++) {
                Appointment b = selected.get(j);
                if (a.getTimeSlot().overlaps(b.getTimeSlot()) && (a.getDoctor().getId() == b.getDoctor().getId()
                        || a.getRoom().getId() == b.getRoom().getId() || r.getPatient().getId() == b.getRequest().getPatient().getId()))
                    throw new IllegalArgumentException("Conflicting locked requests: " + r.getId() + ", " + b.getRequest().getId());
            }
        }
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
            if (time.getMinute() % 15 != 0 || time.getSecond() != 0 || time.getNano() != 0)
                throw new IllegalArgumentException("Window boundaries must align to 15 minutes before clipping");
        }
    }
    private SchedulingInputs() { }
}
