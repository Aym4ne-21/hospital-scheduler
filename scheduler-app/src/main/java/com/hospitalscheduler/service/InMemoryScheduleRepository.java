package com.hospitalscheduler.service;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.FitnessBreakdown;
import com.hospitalscheduler.optimization.OptimizationProblem;
import com.hospitalscheduler.optimization.OptimizationResult;
import com.hospitalscheduler.optimization.OptimizationStatus;
import com.hospitalscheduler.optimization.StoppingPolicy;
import com.hospitalscheduler.persistence.CoreModelMapper;
import com.hospitalscheduler.repository.HospitalWeek;
import com.hospitalscheduler.repository.ScheduleRepository;
import com.hospitalscheduler.repository.ScheduleSnapshot;
import com.hospitalscheduler.repository.ScheduleSnapshot.*;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Implémentation en mémoire de ScheduleRepository (contrat d'Ilyass / V002).
 * Utilise des HashMap, ArrayList, Comparator et boucles for classiques.
 */
public final class InMemoryScheduleRepository implements ScheduleRepository {

    private final Map<String, Stored> byCode = new LinkedHashMap<>();
    private final Map<String, ZoneId> zoneByCode = new HashMap<>();
    private final Map<String, OptimizationResult> resultByCode = new HashMap<>();
    private final CoreModelMapper mapper = new CoreModelMapper();
    private final ZoneId defaultZone;
    private long nextId = 1;

    public InMemoryScheduleRepository() {
        this(DemoInstanceFactory.DEFAULT_ZONE);
    }

    public InMemoryScheduleRepository(ZoneId defaultZone) {
        this.defaultZone = Objects.requireNonNull(defaultZone);
    }

    // [NOTE] Sauvegarde en mémoire un résultat d'optimisation complet (planning + fitness + historique + verrous).
    @Override
    public synchronized StoredResult saveResult(RunMetadata metadata, OptimizationResult result, Set<Long> lockedRequestIds) {
        Objects.requireNonNull(metadata);
        Objects.requireNonNull(result);
        Set<Long> locks = (lockedRequestIds != null) ? Set.copyOf(lockedRequestIds) : Set.of();

        List<Assignment> assignments = mapper.toAssignments(result.bestSchedule(), defaultZone, locks);
        ScheduleSnapshot snapshot = new ScheduleSnapshot(
                metadata.code(), metadata.hospitalCode(), metadata.startsOn(),
                metadata.algorithm(), metadata.parametersJson(), metadata.randomSeed(),
                result.bestFitness(), assignments, result.history(), result.status().name());
        Stored stored = saveCandidate(snapshot);
        zoneByCode.put(metadata.code(), defaultZone);
        resultByCode.put(metadata.code(), result);
        return new StoredResult(stored, result, locks);
    }

    // [NOTE] Recharge un résultat d'optimisation sauvegardé à partir de son code unique.
    @Override
    public synchronized Optional<StoredResult> loadResult(String scheduleCode, OptimizationProblem problem) {
        Objects.requireNonNull(scheduleCode);
        Objects.requireNonNull(problem);
        Stored stored = byCode.get(scheduleCode);
        if (stored == null) {
            return Optional.empty();
        }

        ZoneId zone = zoneByCode.getOrDefault(scheduleCode, defaultZone);
        Schedule schedule = mapper.toSchedule(stored.snapshot(), problem, zone);

        Set<Long> locks = new HashSet<>();
        for (Assignment a : stored.snapshot().assignments()) {
            if (a.locked()) {
                locks.add(a.requestId());
            }
        }

        OptimizationResult savedExec = resultByCode.get(scheduleCode);
        OptimizationResult result;
        if (savedExec != null) {
            result = new OptimizationResult(
                    schedule, savedExec.bestFitness(), savedExec.history(),
                    savedExec.status(), savedExec.stopReason(),
                    savedExec.completedIterations(), savedExec.evaluationCount(),
                    savedExec.activeElapsed(), savedExec.wallElapsed());
        } else {
            FitnessBreakdown fit = stored.snapshot().finalFitness();
            OptimizationStatus optStatus = (fit.hardViolations() == 0)
                    ? OptimizationStatus.FEASIBLE
                    : OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND;
            result = new OptimizationResult(
                    schedule, fit, stored.snapshot().history(),
                    optStatus, StoppingPolicy.StopReason.COMPLETED,
                    0, 0L, Duration.ZERO, Duration.ZERO);
        }
        return Optional.of(new StoredResult(stored, result, locks));
    }

    @Override
    public synchronized Optional<Schedule> loadSchedule(String scheduleCode, OptimizationProblem problem) {
        Optional<StoredResult> resOpt = loadResult(scheduleCode, problem);
        if (resOpt.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(resOpt.get().schedule());
    }

    // [NOTE] Enregistre un snapshot candidat immuable en mémoire et lui attribue un ID unique.
    @Override
    public synchronized Stored saveCandidate(ScheduleSnapshot candidate) {
        Objects.requireNonNull(candidate);
        if (candidate.finalFitness() == null) {
            throw new IllegalArgumentException("Candidate fitness is required");
        }
        if (byCode.containsKey(candidate.code())) {
            throw new IllegalArgumentException("Duplicate schedule code: " + candidate.code());
        }

        List<Assignment> ordered = new ArrayList<>(candidate.assignments());
        ordered.sort(new Comparator<Assignment>() {
            @Override
            public int compare(Assignment a, Assignment b) {
                return Long.compare(a.requestId(), b.requestId());
            }
        });

        ScheduleSnapshot canonical = new ScheduleSnapshot(
                candidate.code(), candidate.hospitalCode(), candidate.startsOn(),
                candidate.algorithm(), candidate.parametersJson(), candidate.randomSeed(),
                candidate.finalFitness(), ordered, candidate.history(), candidate.optimizerStatus());

        long id = nextId;
        nextId++;
        Stored stored = new Stored(
                id,
                canonical,
                Status.CANDIDATE,
                Instant.now().truncatedTo(ChronoUnit.MICROS),
                null);
        byCode.put(candidate.code(), stored);
        zoneByCode.put(candidate.code(), defaultZone);
        return stored;
    }

    @Override
    public synchronized Stored confirmCandidate(String code, long expectedConfirmedVersionId) {
        Stored candidate = byCode.get(code);
        if (candidate == null || candidate.snapshot().finalFitness().hardViolations() != 0)
            throw new IllegalArgumentException("A feasible saved candidate is required");
        if (candidate.status() != Status.CANDIDATE && candidate.status() != Status.CONFIRMED)
            throw new IllegalArgumentException("Archived candidates cannot be confirmed");
        var snapshot = candidate.snapshot();
        for (int i = 0; i < snapshot.assignments().size(); i++) {
            var a = snapshot.assignments().get(i);
            for (int j = i + 1; j < snapshot.assignments().size(); j++) {
                var b = snapshot.assignments().get(j);
                if (a.startsAt().isBefore(b.endsAt()) && b.startsAt().isBefore(a.endsAt())
                        && (a.doctorId() == b.doctorId() || a.roomId() == b.roomId()))
                    throw new IllegalStateException("Overlapping appointments cannot be confirmed");
            }
        }
        var previous = byCode.values().stream().filter(s -> s.status() == Status.CONFIRMED
                && s.snapshot().hospitalCode().equals(snapshot.hospitalCode()) && s.snapshot().startsOn().equals(snapshot.startsOn()))
                .findFirst();
        if (previous.map(Stored::id).orElse(0L) != expectedConfirmedVersionId)
            throw new java.util.ConcurrentModificationException("Confirmed timetable changed; reload first");
        for (Stored stored : byCode.values()) {
            if (stored.status() != Status.CONFIRMED || previous.map(Stored::id).orElse(0L) == stored.id()) continue;
            for (var a : snapshot.assignments()) for (var b : stored.snapshot().assignments()) {
                if (a.startsAt().isBefore(b.endsAt()) && b.startsAt().isBefore(a.endsAt())
                        && (a.doctorId() == b.doctorId() || a.roomId() == b.roomId()))
                    throw new IllegalStateException("Reservation conflicts with a confirmed appointment");
            }
        }
        previous.ifPresent(old -> byCode.put(old.snapshot().code(),
                new Stored(old.id(), old.snapshot(), Status.ARCHIVED, old.createdAt(), old.legacyFitness())));
        Stored confirmed = new Stored(candidate.id(), snapshot, Status.CONFIRMED, candidate.createdAt(), candidate.legacyFitness());
        byCode.put(code, confirmed);
        return confirmed;
    }

    synchronized Optional<OptimizationResult> execution(String code) {
        return Optional.ofNullable(resultByCode.get(code));
    }

    @Override
    public synchronized Optional<Stored> load(String scheduleCode) {
        Objects.requireNonNull(scheduleCode);
        return Optional.ofNullable(byCode.get(scheduleCode));
    }

    // [NOTE] Liste toutes les versions candidates sauvegardées pour un hôpital et une semaine donnés.
    @Override
    public synchronized List<Stored> loadWeek(String hospitalCode, LocalDate startsOn) {
        Objects.requireNonNull(hospitalCode);
        HospitalWeek.requireMonday(startsOn);

        List<Stored> matching = new ArrayList<>();
        for (Stored s : byCode.values()) {
            if (s.snapshot().hospitalCode().equals(hospitalCode)
                    && s.snapshot().startsOn().equals(startsOn)) {
                matching.add(s);
            }
        }
        matching.sort(new Comparator<Stored>() {
            @Override
            public int compare(Stored a, Stored b) {
                int cmp = a.createdAt().compareTo(b.createdAt());
                if (cmp != 0) {
                    return cmp;
                }
                return Long.compare(a.id(), b.id());
            }
        });
        return matching;
    }
}
