package com.hospitalscheduler.service;

import com.hospitalscheduler.experiments.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.config.*;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import com.hospitalscheduler.repository.*;
import com.hospitalscheduler.repository.HospitalWeek.*;
import java.time.Duration;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;

/** Sequential, equal-budget comparison; each instance and actual run is retained for replay. */
public final class ExperimentService {
    public record Report(String code, List<ExperimentRunner.ExperimentRunRow> rows,
                         List<ExperimentRunner.AlgorithmSummary> summaries) { }
    private final HospitalRepository hospitals;
    private final ScheduleRepository schedules;
    private final ExperimentRepository experiments;
    private final OptimizerRegistry registry = OptimizerRegistry.implemented();
    private final OptimizationConfigurationCodec codec = new OptimizationConfigurationCodec();

    public ExperimentService(HospitalRepository hospitals, ScheduleRepository schedules, ExperimentRepository experiments) {
        this.hospitals = hospitals;
        this.schedules = schedules;
        this.experiments = experiments;
    }

    public Report compare(HospitalWeek source, List<Integer> sizes, List<OptimizationConfiguration> configurations,
                          Consumer<String> progress, BooleanSupplier cancelled, boolean tuning) {
        if (configurations.isEmpty() || sizes.isEmpty()) throw new IllegalArgumentException("Choose an algorithm and an instance size");
        var reference = configurations.get(0);
        for (var config : configurations) {
            if (!config.weights().equals(reference.weights()) || !config.stoppingPolicy().equals(reference.stoppingPolicy()))
                throw new IllegalArgumentException("All algorithms must share the same fitness weights and stopping budget");
            if (config.stability().isPresent()) throw new IllegalArgumentException("Use the base fitness for comparisons");
        }
        String code = "EXP-" + UUID.randomUUID();
        List<ExperimentSnapshot.Instance> inputs = new ArrayList<>();
        List<ExperimentSnapshot.Run> saved = new ArrayList<>();
        List<ExperimentRunner.ExperimentRunRow> rows = new ArrayList<>();
        Map<String, Double> optima = new HashMap<>();
        ExperimentRunner runner = new ExperimentRunner();
        for (int size : sizes) {
            if (cancelled.getAsBoolean()) break;
            String label = "n" + size;
            HospitalWeek generated = new InstanceGenerator(size, tuning ? 4040 : 2026, InstanceGenerator.Profile.FAISABLE).generateWeek(source);
            HospitalWeek independent = namespace(generated, code + "-" + size + "-");
            hospitals.saveWeek(independent);
            HospitalWeek week = hospitals.loadWeek(independent.hospital().code(), independent.startsOn()).orElseThrow();
            var problem = HospitalWeekMapper.toOptimizationProblem(week);
            String dataset = HospitalWeekJsonCodec.toJson(week,
                    new HospitalWeekJsonCodec.DatasetMetadata("ExperimentService", size, tuning ? 4040L : 2026L, "FAISABLE"));
            inputs.add(new ExperimentSnapshot.Instance(label, week.hospital().code(), week.startsOn(), size, dataset));
            var weights = configurations.get(0).weights();
            var evaluator = new DefaultFitnessEvaluator(weights.waiting(), weights.idle(), weights.load());
            var initial = new GreedyScheduleConstructor(week.startsOn()).construct(problem, evaluator);
            if (size <= 10) {
                var exact = registry.create("bb.v1", week.startsOn(), "{}");
                var exactRequest = new OptimizationRequest(problem, new OptimizationParameters(42, 100000), evaluator, initial,
                        Set.of(), new StoppingPolicy(100000, Optional.of(Duration.ofSeconds(2)), OptionalInt.empty()), new RunControl());
                var certified = exact.optimize(exactRequest, p -> {});
                if (certified.status() == OptimizationStatus.OPTIMAL) optima.put(label, certified.bestFitness().softCost());
            }
            var instance = new ExperimentRunner.ExperimentInstance(label, week.startsOn(), problem, initial, Set.of(), optima.get(label));
            for (var configuration : configurations) {
                if (size > 15 && configuration.algorithmId().equals("bb.v1")) continue;
                var budget = configuration.stoppingPolicy();
                for (long seed : ExperimentRunner.DEFAULT_TWENTY_SEEDS) {
                    if (cancelled.getAsBoolean()) break;
                    progress.accept(label + " · " + configuration.algorithmId() + " · graine " + seed);
                    var actual = new OptimizationConfiguration(configuration.algorithmId(), seed, budget.maxIterations(),
                            budget.maxActiveTime(), budget.maxStagnantIterations(), configuration.weights(),
                            "saved-schedule.v1", configuration.engineConfigJson());
                    var spec = new ExperimentRunner.AlgorithmSpec(actual.algorithmId(), actual.engineConfigJson(), monday -> new Optimizer() {
                        private final Optimizer delegate = registry.create(actual.algorithmId(), monday, actual.engineConfigJson());
                        @Override public String getName() { return delegate.getName(); }
                        @Override public OptimizationResult optimize(OptimizationRequest request, ProgressListener listener) {
                            var monitor = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
                            OptimizationResult result;
                            try {
                                monitor.scheduleAtFixedRate(() -> { if (cancelled.getAsBoolean()) request.runControl().cancel(); },
                                        0, 20, java.util.concurrent.TimeUnit.MILLISECONDS);
                                result = delegate.optimize(request, listener);
                            } finally { monitor.shutdownNow(); }
                            String runCode = "LAB-" + UUID.randomUUID();
                            var metadata = new ScheduleSnapshot.RunMetadata(runCode, week.hospital().code(), week.startsOn(),
                                    registry.algorithm(actual.algorithmId()), codec.encode(actual), seed);
                            schedules.saveResult(metadata, result, Set.of());
                            saved.add(new ExperimentSnapshot.Run(label, runCode));
                            return result;
                        }
                    });
                    rows.addAll(runner.runMatrix(List.of(instance), List.of(spec), List.of(seed), evaluator, budget));
                }
            }
        }
        String raw = CsvExporter.exportRawRuns(rows);
        String settings = "{\"rawCsv\":" + HospitalWeekJsonCodec.quoteJson(raw) + ",\"optima\":{"
                + optima.entrySet().stream().map(e -> HospitalWeekJsonCodec.quoteJson(e.getKey()) + ":" + e.getValue())
                .collect(java.util.stream.Collectors.joining(",")) + "},\"cancelled\":" + cancelled.getAsBoolean() + "}";
        experiments.save(new ExperimentSnapshot(code, "Comparaison des algorithmes", settings, inputs, saved));
        return new Report(code, List.copyOf(rows), runner.summarizeAndRank(rows, optima));
    }

    public List<ExperimentSnapshot.Summary> savedStatistics(String code) {
        return experiments.summarize(code);
    }

    public Report load(String code) {
        var stored = experiments.load(code).orElseThrow(() -> new NoSuchElementException("Expérience introuvable"));
        var settings = HospitalWeekJsonCodec.parseObjectJson(stored.snapshot().settingsJson());
        var rawRows = CsvExporter.readRawRuns((String)settings.get("rawCsv"));
        Map<String, List<FitnessBreakdown>> histories = new HashMap<>();
        for (var run : stored.snapshot().runs()) {
            var snapshot = schedules.load(run.scheduleCode()).orElseThrow().snapshot();
            var config = codec.decode(snapshot.parametersJson());
            histories.put(run.instanceCode() + "|" + config.algorithmId() + "|" + config.engineConfigJson() + "|" + config.seed(), snapshot.history());
        }
        var rows = rawRows.stream().map(r -> new ExperimentRunner.ExperimentRunRow(r.instanceName(), r.instanceSize(), r.algorithmId(),
                r.configLabel(), r.seed(), r.succeeded(), r.status(), r.stopReason(), r.hardViolations(), r.softCost(), r.feasible(),
                r.completedIterations(), r.evaluationCount(), r.activeElapsedMillis(), r.wallElapsedMillis(),
                histories.getOrDefault(r.instanceName() + "|" + r.algorithmId() + "|" + r.configLabel() + "|" + r.seed(), List.of()), r.errorMessage())).toList();
        Map<String, Double> optima = new HashMap<>();
        if (settings.get("optima") instanceof Map<?,?> map) map.forEach((key,value) -> optima.put(key.toString(), ((Number)value).doubleValue()));
        return new Report(code, rows, new ExperimentRunner().summarizeAndRank(rows, optima));
    }

    /** Each comparison owns its entities so generating sizes never rewrites the staff's hospital. */
    static HospitalWeek namespace(HospitalWeek w, String prefix) {
        java.util.function.Function<String,String> code = v -> prefix + v;
        return new HospitalWeek(new Hospital(0, code.apply(w.hospital().code()), w.hospital().name(), w.hospital().timeZone()), w.startsOn(),
                w.departments().stream().map(d -> new Department(0, code.apply(d.code()), d.name())).toList(),
                w.specialties().stream().map(s -> new Specialty(0, code.apply(s.code()), code.apply(s.departmentCode()), s.name())).toList(),
                w.doctors().stream().map(d -> new Doctor(0, code.apply(d.code()), code.apply(d.departmentCode()), d.displayName(), null,
                        d.specialtyCodes().stream().map(code).toList(), d.availability(), d.absences(), d.breaks())).toList(),
                w.roomTypes(), w.equipment(),
                w.rooms().stream().map(r -> new Room(0, code.apply(r.code()), code.apply(r.departmentCode()), r.roomTypeCode(), r.name(), r.equipment())).toList(),
                w.patients().stream().map(p -> new Patient(0, code.apply(p.code()), p.displayName(), null, p.availability(), p.preferences())).toList(),
                w.requests().stream().map(r -> new Request(0, code.apply(r.code()), code.apply(r.patientCode()), code.apply(r.specialtyCode()),
                        r.requiredRoomTypeCode(), r.durationMinutes(), r.urgency(), r.requestedAt(), r.status(), r.availability(), r.equipment())).toList());
    }
}
