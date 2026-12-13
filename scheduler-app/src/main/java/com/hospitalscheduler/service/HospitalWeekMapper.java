package com.hospitalscheduler.service;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.OptimizationProblem;
import com.hospitalscheduler.optimization.OptimizationResult;
import com.hospitalscheduler.persistence.CoreModelMapper;
import com.hospitalscheduler.repository.HospitalWeek;
import com.hospitalscheduler.repository.ScheduleSnapshot;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Utilitaire UI/Service s'appuyant directement sur le CoreModelMapper officiel d'Ilyass
 * et fournissant les codes couleurs/libellés d'urgence pour l'interface.
 */
public final class HospitalWeekMapper {

    private static final CoreModelMapper CORE_MAPPER = new CoreModelMapper();

    private HospitalWeekMapper() {}

    // [NOTE] Convertit l'urgence DB (URGENT/PRIORITY/ROUTINE) en entier Core (3/2/1).
    public static int toCoreUrgency(HospitalWeek.Urgency urgency) {
        if (urgency == null) {
            return 1;
        }
        switch (urgency) {
            case URGENT:
                return 3;
            case PRIORITY:
                return 2;
            default:
                return 1;
        }
    }

    // [NOTE] Convertit l'entier d'urgence Core (3/2/1) vers l'enum DB HospitalWeek.Urgency.
    public static HospitalWeek.Urgency fromCoreUrgency(int urgency) {
        if (urgency >= 3) {
            return HospitalWeek.Urgency.URGENT;
        }
        if (urgency == 2) {
            return HospitalWeek.Urgency.PRIORITY;
        }
        return HospitalWeek.Urgency.ROUTINE;
    }

    // [NOTE] Retourne la couleur d'accent hexadécimale associée au niveau d'urgence (rouge/orange/vert).
    public static String urgencyColorHex(int urgency) {
        HospitalWeek.Urgency u = fromCoreUrgency(urgency);
        if (u == HospitalWeek.Urgency.URGENT) {
            return "#EF4444";
        } else if (u == HospitalWeek.Urgency.PRIORITY) {
            return "#F59E0B";
        } else {
            return "#10B981";
        }
    }

    // [NOTE] Retourne la couleur de fond pastel d'un bloc de rendez-vous selon son urgence.
    public static String urgencyBgColorHex(int urgency) {
        HospitalWeek.Urgency u = fromCoreUrgency(urgency);
        if (u == HospitalWeek.Urgency.URGENT) {
            return "#FEE2E2";
        } else if (u == HospitalWeek.Urgency.PRIORITY) {
            return "#FEF3C7";
        } else {
            return "#D1FAE5";
        }
    }

    // [NOTE] Traduit la semaine DB (Ilyass) en OptimizationProblem (Aymane) via CoreModelMapper.
    public static OptimizationProblem toOptimizationProblem(HospitalWeek week) {
        Objects.requireNonNull(week);
        HospitalWeek normalized = ensurePositiveIdsForPreview(week);
        return CORE_MAPPER.toProblem(normalized);
    }

    // [NOTE] Donne temporairement des IDs positifs aux entités id=0 non encore enregistrées en base.
    static HospitalWeek ensurePositiveIdsForPreview(HospitalWeek week) {
        boolean needsIds = week.hospital().id() <= 0;
        for (HospitalWeek.Doctor d : week.doctors()) {
            if (d.id() <= 0) needsIds = true;
        }
        for (HospitalWeek.Room r : week.rooms()) {
            if (r.id() <= 0) needsIds = true;
        }
        for (HospitalWeek.Patient p : week.patients()) {
            if (p.id() <= 0) needsIds = true;
        }
        for (HospitalWeek.Request r : week.requests()) {
            if (r.id() <= 0) needsIds = true;
        }
        if (!needsIds) {
            return week;
        }

        long seq = java.util.stream.LongStream.concat(
                java.util.stream.LongStream.concat(week.doctors().stream().mapToLong(HospitalWeek.Doctor::id), week.rooms().stream().mapToLong(HospitalWeek.Room::id)),
                java.util.stream.LongStream.concat(week.patients().stream().mapToLong(HospitalWeek.Patient::id), week.requests().stream().mapToLong(HospitalWeek.Request::id)))
                .max().orElse(0) + 1;
        List<HospitalWeek.Doctor> docs = new ArrayList<>();
        for (HospitalWeek.Doctor d : week.doctors()) {
            long id = (d.id() > 0) ? d.id() : seq++;
            docs.add(new HospitalWeek.Doctor(id, d.code(), d.departmentCode(), d.displayName(), d.email(),
                    d.specialtyCodes(), d.availability(), d.absences(), d.breaks()));
        }
        List<HospitalWeek.Room> rooms = new ArrayList<>();
        for (HospitalWeek.Room r : week.rooms()) {
            long id = (r.id() > 0) ? r.id() : seq++;
            rooms.add(new HospitalWeek.Room(id, r.code(), r.departmentCode(), r.roomTypeCode(), r.name(), r.equipment()));
        }
        List<HospitalWeek.Patient> pats = new ArrayList<>();
        for (HospitalWeek.Patient p : week.patients()) {
            long id = (p.id() > 0) ? p.id() : seq++;
            pats.add(new HospitalWeek.Patient(id, p.code(), p.displayName(), p.email(), p.availability(), p.preferences()));
        }
        List<HospitalWeek.Request> reqs = new ArrayList<>();
        for (HospitalWeek.Request r : week.requests()) {
            long id = (r.id() > 0) ? r.id() : seq++;
            reqs.add(new HospitalWeek.Request(id, r.code(), r.patientCode(), r.specialtyCode(),
                    r.requiredRoomTypeCode(), r.durationMinutes(), r.urgency(), r.requestedAt(),
                    r.status(), r.availability(), r.equipment()));
        }
        HospitalWeek.Hospital hospital = week.hospital().id() > 0 ? week.hospital() : new HospitalWeek.Hospital(
                seq++, week.hospital().code(), week.hospital().name(), week.hospital().timeZone());
        return new HospitalWeek(hospital, week.startsOn(), week.departments(), week.specialties(),
                docs, week.roomTypes(), week.equipment(), rooms, pats, reqs);
    }

    /** UI/import IDs may belong to another repository; codes are the stable storage identity. */
    static HospitalWeek withoutStorageIds(HospitalWeek w) {
        return new HospitalWeek(new HospitalWeek.Hospital(0,w.hospital().code(),w.hospital().name(),w.hospital().timeZone()),w.startsOn(),
                w.departments().stream().map(d -> new HospitalWeek.Department(0,d.code(),d.name())).toList(),
                w.specialties().stream().map(d -> new HospitalWeek.Specialty(0,d.code(),d.departmentCode(),d.name())).toList(),
                w.doctors().stream().map(d -> new HospitalWeek.Doctor(0,d.code(),d.departmentCode(),d.displayName(),d.email(),d.specialtyCodes(),d.availability(),d.absences(),d.breaks())).toList(),
                w.roomTypes().stream().map(d -> new HospitalWeek.RoomType(0,d.code(),d.name())).toList(),
                w.equipment().stream().map(d -> new HospitalWeek.Equipment(0,d.code(),d.name())).toList(),
                w.rooms().stream().map(d -> new HospitalWeek.Room(0,d.code(),d.departmentCode(),d.roomTypeCode(),d.name(),d.equipment())).toList(),
                w.patients().stream().map(d -> new HospitalWeek.Patient(0,d.code(),d.displayName(),d.email(),d.availability(),d.preferences())).toList(),
                w.requests().stream().map(d -> new HospitalWeek.Request(0,d.code(),d.patientCode(),d.specialtyCode(),d.requiredRoomTypeCode(),d.durationMinutes(),d.urgency(),d.requestedAt(),d.status(),d.availability(),d.equipment())).toList());
    }

    // [NOTE] Convertit un OptimizationResult Core en ScheduleSnapshot prêt à être sauvegardé en DB.
    public static ScheduleSnapshot toScheduleSnapshot(
            String scheduleCode,
            HospitalWeek week,
            ScheduleSnapshot.Algorithm algorithm,
            String parametersJson,
            long randomSeed,
            OptimizationResult result,
            Set<Long> lockedRequestIds) {

        ZoneId zone = week.hospital().timeZone();
        Set<Long> locks = (lockedRequestIds != null) ? lockedRequestIds : Set.of();
        List<ScheduleSnapshot.Assignment> assignments = CORE_MAPPER.toAssignments(result.bestSchedule(), zone, locks);

        return new ScheduleSnapshot(
                scheduleCode,
                week.hospital().code(),
                week.startsOn(),
                algorithm,
                parametersJson,
                randomSeed,
                result.bestFitness(),
                assignments,
                result.history(),
                result.status().name());
    }

    // [NOTE] Reconstruit un Schedule Core à partir d'une version sauvegardée en DB (ScheduleSnapshot.Stored).
    public static Schedule fromScheduleSnapshot(ScheduleSnapshot.Stored stored, HospitalWeek week, OptimizationProblem problem) {
        return CORE_MAPPER.toSchedule(stored.snapshot(), problem, week.hospital().timeZone());
    }
}
