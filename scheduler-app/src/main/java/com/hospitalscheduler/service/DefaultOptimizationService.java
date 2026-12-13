package com.hospitalscheduler.service;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.config.*;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import com.hospitalscheduler.persistence.CoreModelMapper;
import com.hospitalscheduler.repository.*;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;

/** Repository-backed scheduling; execution and candidate saving are separate actions. */
public final class DefaultOptimizationService implements OptimizationService {
    private final HospitalRepository hospitals;
    private final ScheduleRepository schedules;
    private final Function<HospitalWeek, OptimizationProblem> mapper;
    private final OptimizerRegistry registry;
    private final OptimizationConfigurationCodec codec = new OptimizationConfigurationCodec();
    private final Map<PreparedSchedule, String> origins = Collections.synchronizedMap(new WeakHashMap<>());

    public DefaultOptimizationService(HospitalRepository hospitals, ScheduleRepository schedules,
            Function<HospitalWeek, OptimizationProblem> mapper, OptimizerRegistry registry) {
        this.hospitals = Objects.requireNonNull(hospitals); this.schedules = Objects.requireNonNull(schedules);
        this.mapper = Objects.requireNonNull(mapper); this.registry = Objects.requireNonNull(registry);
    }

    @Override public PreparedSchedule prepare(String hospitalCode, LocalDate monday, Optional<String> initialScheduleCode,
                                               Set<Long> additionalLockedRequestIds) {
        return prepare(hospitalCode, monday, initialScheduleCode, additionalLockedRequestIds, Optional.empty());
    }

    /** Prepares from an immutable stored timetable against freshly loaded hospital data. */
    PreparedSchedule prepareRescheduling(ScheduleSnapshot.Stored source, Set<Long> additionalLockedRequestIds) {
        return prepare(source.snapshot().hospitalCode(), source.snapshot().startsOn(), Optional.empty(),
                additionalLockedRequestIds, Optional.of(source));
    }

    private PreparedSchedule prepare(String hospitalCode, LocalDate monday, Optional<String> initialScheduleCode,
                                     Set<Long> additionalLockedRequestIds, Optional<ScheduleSnapshot.Stored> source) {
        text(hospitalCode); HospitalWeek.requireMonday(monday); Objects.requireNonNull(initialScheduleCode);
        Set<Long> locks = new HashSet<>(Set.copyOf(additionalLockedRequestIds));
        HospitalWeek week = hospitals.loadWeek(hospitalCode, monday)
                .orElseThrow(() -> new NoSuchElementException("Hospital week not found: " + hospitalCode + " / " + monday));
        if (!week.hospital().code().equals(hospitalCode) || !week.startsOn().equals(monday)) throw new IllegalArgumentException("Repository returned another hospital week");
        SchedulingInputs.week(week);
        OptimizationProblem problem = Objects.requireNonNull(mapper.apply(week));
        SchedulingInputs.mappedIds(week, problem);
        Schedule seed;
        if (source.isPresent()) {
            var snapshot = source.get().snapshot();
            snapshot.assignments().stream().filter(ScheduleSnapshot.Assignment::locked).forEach(a -> locks.add(a.requestId()));
            Schedule previous = new CoreModelMapper().toSchedule(snapshot, problem, week.hospital().timeZone());
            seed = new ReschedulingService(monday).prepareInitialSchedule(problem, previous, locks);
        } else if (initialScheduleCode.isPresent()) {
            String code = initialScheduleCode.get();
            var saved = load(code, problem).orElseThrow(() -> new NoSuchElementException("Saved result not found: " + code));
            if (!saved.stored().snapshot().hospitalCode().equals(hospitalCode) || !saved.stored().snapshot().startsOn().equals(monday))
                throw new IllegalArgumentException("Saved result belongs to another hospital or week");
            locks.addAll(saved.lockedRequestIds()); seed = saved.schedule();
        } else seed = new GreedyScheduleConstructor(monday).createSeed(problem, List.of());
        SchedulingInputs.locks(problem, seed, locks);
        PreparedSchedule prepared = new PreparedSchedule(week, problem, seed, locks);
        origins.put(prepared, source.isPresent() || initialScheduleCode.isPresent() ? "saved-schedule.v1" : "structural-seed.v1");
        return prepared;
    }

    /** Prepare an editor snapshot without replacing the current locked assignments. */
    public PreparedSchedule prepareCurrent(HospitalWeek week, Schedule current, Set<Long> locks) {
        SchedulingInputs.week(week);
        OptimizationProblem problem = mapper.apply(week);
        SchedulingInputs.mappedIds(week, problem);
        boolean hasCurrent = !current.getAppointments().isEmpty();
        Schedule seed = hasCurrent ? new ReschedulingService(week.startsOn()).prepareInitialSchedule(problem, current, locks)
                : new GreedyScheduleConstructor(week.startsOn()).createSeed(problem, List.of());
        SchedulingInputs.locks(problem, seed, locks);
        PreparedSchedule prepared = new PreparedSchedule(week, problem, seed, locks);
        origins.put(prepared, hasCurrent ? "saved-schedule.v1" : "structural-seed.v1");
        return prepared;
    }

    public String initialization(PreparedSchedule prepared) {
        return Objects.requireNonNull(origins.get(prepared), "Prepare the run with this service first");
    }

    /** Builds the evaluator and typed settings from the same validated configuration. */
    public RunSettings settings(PreparedSchedule prepared, String scheduleCode, OptimizationConfiguration config) {
        requireOrigin(prepared, config);
        var metadata = new ScheduleSnapshot.RunMetadata(scheduleCode, prepared.week().hospital().code(), prepared.week().startsOn(),
                registry.algorithm(config.algorithmId()), codec.encode(config), config.seed());
        return new RunSettings(metadata, config.engineConfigJson(), config.parameters(), config.stoppingPolicy(), codec.evaluator(config, prepared.problem()));
    }

    @Override public ExecutionPlan plan(PreparedSchedule prepared, RunSettings settings) {
        Objects.requireNonNull(settings);
        OptimizationConfiguration config = configuration(settings.metadata());
        requireOrigin(prepared, config);
        if (!config.parameters().equals(settings.parameters()) || !config.stoppingPolicy().equals(settings.stoppingPolicy())
                || !codec.matchesEvaluator(config, settings.evaluator(), prepared.problem()))
            throw new IllegalArgumentException("Typed settings or evaluator differ from persisted configuration; use settings(...) to create them");
        String engine = codec.engineConfig(config.algorithmId(), settings.engineConfigJson());
        if (!engine.equals(config.engineConfigJson())) throw new IllegalArgumentException("Engine settings differ from persisted configuration");
        return new ExecutionPlan(prepared, settings, registry.create(config.algorithmId(), prepared.week().startsOn(), engine));
    }

    @Override public ScheduleSnapshot.StoredResult save(CompletedRun run) {
        Objects.requireNonNull(run);
        requireOrigin(run.prepared(), configuration(run.metadata()));
        var written = schedules.saveResult(run.metadata(), run.result(), run.prepared().lockedRequestIds());
        long storedId = written == null ? 0 : written.stored().id();
        try {
            verify(run, canonical(written, run.prepared().problem()));
            var reloaded = load(run.metadata().code(), run.prepared().problem())
                    .orElseThrow(() -> new IllegalStateException("Saved result missing during read-back"));
            verify(run, reloaded);
            if (reloaded.stored().id() != storedId) throw new IllegalStateException("Read-back returned another stored identity");
            return reloaded;
        } catch (RuntimeException failure) {
            throw new SavedCandidateVerificationException(run.metadata().code(), storedId, failure);
        }
    }

    @Override public Optional<ScheduleSnapshot.StoredResult> load(String scheduleCode, OptimizationProblem problem) {
        text(scheduleCode); OptimizationProblemValidator.validate(problem);
        var loaded = schedules.loadResult(scheduleCode, problem);
        if (loaded.isEmpty()) {
            if (schedules.load(scheduleCode).isPresent()) throw new IllegalStateException("Stored version has no complete optimizer execution metadata");
            return Optional.empty();
        }
        var result = canonical(loaded.get(), problem);
        if (!result.stored().snapshot().code().equals(scheduleCode)) throw new IllegalStateException("Repository returned another schedule code");
        return Optional.of(result);
    }

    private ScheduleSnapshot.StoredResult canonical(ScheduleSnapshot.StoredResult stored, OptimizationProblem problem) {
        Objects.requireNonNull(stored);
        var snapshot = stored.stored().snapshot(); var result = stored.result();
        OptimizationConfiguration config = configuration(new ScheduleSnapshot.RunMetadata(snapshot.code(), snapshot.hospitalCode(), snapshot.startsOn(), snapshot.algorithm(), snapshot.parametersJson(), snapshot.randomSeed()));
        if (result.evaluationCount() < 1 || snapshot.optimizerStatus() == null || !snapshot.optimizerStatus().equals(result.status().name())
                || !Objects.equals(snapshot.finalFitness(), result.bestFitness()) || !snapshot.history().equals(result.history()))
            throw new IllegalStateException("Stored result lacks consistent execution metadata or fitness diagnostics");
        Set<Long> flags = new HashSet<>(); snapshot.assignments().stream().filter(ScheduleSnapshot.Assignment::locked).forEach(a -> flags.add(a.requestId()));
        if (!flags.equals(stored.lockedRequestIds())) throw new IllegalStateException("Stored lock metadata differs from assignments");
        Schedule schedule = SchedulingInputs.canonical(result.bestSchedule(), problem);
        new Neighborhood(snapshot.startsOn()).enumerate(problem, schedule, flags, () -> false);
        if (config.stability().isPresent()) {
            if (!config.stability().get().monday().equals(snapshot.startsOn())
                    || !codec.evaluator(config, problem).evaluate(problem, schedule).equals(result.bestFitness()))
                throw new IllegalStateException("Stored stability fitness cannot be reproduced with supplied hospital data");
        }
        var assignments = new HashMap<Long, ScheduleSnapshot.Assignment>(); snapshot.assignments().forEach(a -> assignments.put(a.requestId(), a));
        if (assignments.size() != schedule.getAppointments().size()) throw new IllegalStateException("Stored assignments differ from result");
        for (Appointment a : schedule.getAppointments()) {
            var assignment = assignments.get(a.getRequest().getId());
            if (assignment == null || assignment.doctorId() != a.getDoctor().getId() || assignment.roomId() != a.getRoom().getId())
                throw new IllegalStateException("Stored resource metadata differs from result");
        }
        return new ScheduleSnapshot.StoredResult(stored.stored(), new OptimizationResult(schedule, result.bestFitness(), result.history(),
                result.status(), result.stopReason(), result.completedIterations(), result.evaluationCount(), result.activeElapsed(), result.wallElapsed()), flags);
    }
    private OptimizationConfiguration configuration(ScheduleSnapshot.RunMetadata metadata) {
        OptimizationConfiguration config = codec.decode(metadata.parametersJson());
        if (metadata.randomSeed() != config.seed() || !metadata.algorithm().equals(registry.algorithm(config.algorithmId())))
            throw new IllegalArgumentException("Algorithm metadata or seed differs from configuration");
        return config;
    }
    private void requireOrigin(PreparedSchedule prepared, OptimizationConfiguration config) {
        Objects.requireNonNull(prepared); Objects.requireNonNull(config);
        if (config.stability().isPresent() && !config.stability().get().monday().equals(prepared.week().startsOn()))
            throw new IllegalArgumentException("Stability objective belongs to another week");
        if (!config.initialization().equals(origins.get(prepared))) throw new IllegalArgumentException("Prepare inputs with this service using the configured initialization policy");
    }
    private void verify(CompletedRun expected, ScheduleSnapshot.StoredResult actual) {
        var metadata = expected.metadata(); var snapshot = actual.stored().snapshot();
        if (actual.stored().status() != ScheduleSnapshot.Status.CANDIDATE || !snapshot.code().equals(metadata.code())
                || !snapshot.hospitalCode().equals(metadata.hospitalCode()) || !snapshot.startsOn().equals(metadata.startsOn())
                || !snapshot.algorithm().equals(metadata.algorithm()) || !codec.decode(snapshot.parametersJson()).equals(codec.decode(metadata.parametersJson()))
                || snapshot.randomSeed() != metadata.randomSeed() || !actual.lockedRequestIds().equals(expected.prepared().lockedRequestIds())
                || !sameResult(expected.result(), actual.result())) throw new IllegalStateException("Candidate round-trip changed result or metadata");
        Map<Long, ScheduleSnapshot.Assignment> assignments = new HashMap<>();
        snapshot.assignments().forEach(a -> assignments.put(a.requestId(), a));
        for (Appointment a : expected.result().bestSchedule().getAppointments()) {
            var stored = assignments.get(a.getRequest().getId());
            var zone = expected.prepared().week().hospital().timeZone();
            if (stored == null || !stored.startsAt().equals(CoreModelMapper.toInstant(a.getTimeSlot().getStart(), zone))
                    || !stored.endsAt().equals(CoreModelMapper.toInstant(a.getTimeSlot().getEnd(), zone)))
                throw new IllegalStateException("Candidate round-trip changed assignment instants or hospital time zone");
        }
    }
    private static boolean sameResult(OptimizationResult a, OptimizationResult b) {
        return CanonicalScheduleSerializer.serialize(a.bestSchedule()).equals(CanonicalScheduleSerializer.serialize(b.bestSchedule()))
                && a.bestFitness().equals(b.bestFitness()) && a.history().equals(b.history()) && a.status() == b.status() && a.stopReason() == b.stopReason()
                && a.completedIterations() == b.completedIterations() && a.evaluationCount() == b.evaluationCount()
                && a.activeElapsed().equals(b.activeElapsed()) && a.wallElapsed().equals(b.wallElapsed());
    }
    private static void text(String value) { if (Objects.requireNonNull(value).isBlank()) throw new IllegalArgumentException("Identifier cannot be blank"); }

    /** A candidate was written; retrying the write could duplicate it. Retains the known stored identity. */
    public static final class SavedCandidateVerificationException extends ScheduleRepositoryException {
        private static final long serialVersionUID = 1L;
        private final String scheduleCode;
        private final long storedId;
        SavedCandidateVerificationException(String scheduleCode, long storedId, Throwable cause) {
            super("Candidate was saved but verification failed: " + scheduleCode + " (ID " + storedId + ")", cause);
            this.scheduleCode = scheduleCode; this.storedId = storedId;
        }
        public String scheduleCode() { return scheduleCode; }
        public long storedId() { return storedId; }
    }
}
