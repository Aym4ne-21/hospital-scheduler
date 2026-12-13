package com.hospitalscheduler.repository;

import com.hospitalscheduler.optimization.FitnessBreakdown;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Set;

/** Instances retain the full source JSON; runs reference results saved through ScheduleRepository. */
public record ExperimentSnapshot(String code, String name, String settingsJson,
                                 List<Instance> instances, List<Run> runs) {
    public ExperimentSnapshot {
        text(code);
        text(name);
        Objects.requireNonNull(settingsJson);
        instances = List.copyOf(instances);
        runs = List.copyOf(runs);
        Set<String> instanceCodes = new HashSet<>();
        for (Instance instance : instances) {
            if (!instanceCodes.add(instance.code())) throw new IllegalArgumentException("Duplicate instance code");
        }
        Set<String> scheduleCodes = new HashSet<>();
        for (Run run : runs) {
            if (!instanceCodes.contains(run.instanceCode())) throw new IllegalArgumentException("Unknown run instance");
            if (!scheduleCodes.add(run.scheduleCode())) throw new IllegalArgumentException("Duplicate saved run");
        }
    }

    public record Instance(String code, String hospitalCode, LocalDate startsOn, int requestCount, String datasetJson) {
        public Instance {
            text(code);
            text(hospitalCode);
            HospitalWeek.requireMonday(startsOn);
            if (requestCount < 0) throw new IllegalArgumentException("Request count must be nonnegative");
            Objects.requireNonNull(datasetJson);
        }
    }

    public record Run(String instanceCode, String scheduleCode) {
        public Run {
            text(instanceCode);
            text(scheduleCode);
        }
    }

    public record Stored(long id, Instant createdAt, ExperimentSnapshot snapshot) { }

    /** Grouped by instance, algorithm and parameters with the top-level seed removed. All saved results count. */
    public record Summary(String instanceCode, ScheduleSnapshot.Algorithm algorithm, String parametersJson,
                          long runCount, long feasibleCount, FitnessBreakdown bestFitness,
                          double meanHardViolations, double meanSoftCost, OptionalDouble sampleStddevSoftCost,
                          double meanWallSeconds) { }

    private static void text(String value) {
        if (Objects.requireNonNull(value).isBlank()) throw new IllegalArgumentException("Text must not be blank");
    }
}
