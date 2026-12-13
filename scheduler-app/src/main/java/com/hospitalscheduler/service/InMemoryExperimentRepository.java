package com.hospitalscheduler.service;

import com.hospitalscheduler.repository.*;
import com.hospitalscheduler.experiments.StatisticsCalculator;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/** Offline session storage using the same experiment port as PostgreSQL. */
public final class InMemoryExperimentRepository implements ExperimentRepository {
    private final Map<String, ExperimentSnapshot.Stored> stored = new LinkedHashMap<>();
    private final ScheduleRepository schedules;
    private long sequence;

    public InMemoryExperimentRepository(ScheduleRepository schedules) { this.schedules = schedules; }
    @Override public synchronized ExperimentSnapshot.Stored save(ExperimentSnapshot experiment) {
        if (stored.containsKey(experiment.code())) throw new IllegalArgumentException("Experiment code already exists");
        for (var run : experiment.runs()) {
            if (schedules.load(run.scheduleCode()).isEmpty()) throw new IllegalArgumentException("Unknown saved run");
        }
        var result = new ExperimentSnapshot.Stored(++sequence, Instant.now(), experiment);
        stored.put(experiment.code(), result);
        return result;
    }
    private static String withoutSeed(String json) {
        return json.replaceFirst("\"seed\":-?[0-9]+,", "");
    }
    @Override public synchronized Optional<ExperimentSnapshot.Stored> load(String code) {
        return Optional.ofNullable(stored.get(code));
    }
    @Override public synchronized List<ExperimentSnapshot.Summary> summarize(String code) {
        var experiment = load(code);
        if (experiment.isEmpty()) return List.of();
        Map<String,List<ScheduleSnapshot>> groups = new LinkedHashMap<>();
        for (var run : experiment.get().snapshot().runs()) {
            var snapshot = schedules.load(run.scheduleCode()).orElseThrow().snapshot();
            groups.computeIfAbsent(run.instanceCode() + "|" + snapshot.algorithm().code() + "|" + withoutSeed(snapshot.parametersJson()), k -> new ArrayList<>()).add(snapshot);
        }
        List<ExperimentSnapshot.Summary> result = new ArrayList<>();
        for (var group : groups.entrySet()) {
            var snapshots = group.getValue();
            var stats = StatisticsCalculator.summarize(snapshots.stream().map(s -> s.finalFitness().softCost()).toList());
            var best = snapshots.stream().map(ScheduleSnapshot::finalFitness).min((a,b) -> a.isBetterThan(b) ? -1 : b.isBetterThan(a) ? 1 : 0).orElseThrow();
            result.add(new ExperimentSnapshot.Summary(group.getKey().split("\\|")[0], snapshots.get(0).algorithm(), withoutSeed(snapshots.get(0).parametersJson()),
                    snapshots.size(), snapshots.stream().filter(s -> s.finalFitness().hardViolations() == 0).count(), best,
                    snapshots.stream().mapToInt(s -> s.finalFitness().hardViolations()).average().orElse(0),
                    stats.mean(), stats.sampleStdDev(), snapshots.stream().mapToDouble(s ->
                            schedules instanceof InMemoryScheduleRepository memory ? memory.execution(s.code()).orElseThrow().wallElapsed().toNanos() * 1e-9 : 0)
                            .average().orElse(0)));

        }
        return List.copyOf(result);
    }
}
