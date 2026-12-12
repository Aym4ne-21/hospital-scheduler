# Experiment storage and exact reference

Branch `feat/experiment-persistence` starts from merged `develop` at `ccfdf5e`.

## Store and reopen a comparison

`V003__experiments.sql` adds `experiment`, `experiment_instance` and `experiment_run`.
The JDBC implementation uses the existing schedule tables for assignments, algorithm,
parameters, seed, final fitness, durations and history.

1. Save the hospital week with `HospitalRepository`, then save each completed
   `OptimizationResult` through `ScheduleRepository.saveResult`.
2. Create an `ExperimentSnapshot.Instance` with a code, hospital code, Monday,
   request count and the frozen input dataset JSON.
3. Associate each saved schedule code with that instance and save the comparison.

```java
var instance = new ExperimentSnapshot.Instance(
        "reference-6", hospitalCode, monday, 6, datasetJson);
var experiment = new ExperimentSnapshot(
        "comparison-1", "Reference comparison", experimentSettingsJson,
        List.of(instance),
        List.of(new ExperimentSnapshot.Run("reference-6", savedScheduleCode)));
ExperimentRepository repository = new ExperimentRepositoryJdbc(dataSource);
var stored = repository.save(experiment);
var statistics = repository.summarize("comparison-1");
```

The experiment and both batches commit together. Invalid references, mismatched
hospital/week/request count or invalid JSON roll back the new experiment.
Previously saved schedules remain available. Experiment codes are immutable.

`load(code)` returns the frozen instances and saved schedule codes. Use
`ScheduleRepository.load(scheduleCode)` for stored metadata and fitness history,
or `loadResult(scheduleCode, originalProblem)` for the full result and locks.
Build the original problem from the frozen dataset when replaying.

SQL summaries group by instance, algorithm and settings with the top-level
`seed` removed. They include run/feasible counts, best hard/soft fitness,
mean violations, mean/sample standard deviation of soft cost and mean runtime.
Nonfeasible results count in the averages. A single result has an undefined sample
standard deviation, represented by `OptionalDouble.empty()`.
A saved history's point index retains the existing `OptimizationResult.history()` order.

## Six-request reference for Amine

Load `datasets/exact-reference-6.json` with the existing dataset loader.
Tests can use `SixRequestReference` in `scheduler-test-support`.

There is one doctor, one room and six 15-minute requests between 09:00 and 10:30
UTC on Monday 2026-11-30. Urgency values are `3,3,2,2,1,1`.
With default fitness weights `(1,1,1)`, the optimum is **H=0, S=22**.

All six slots must be filled. Higher urgency goes earlier. The waiting score is
`3×0 + 3×1 + 2×2 + 2×3 + 1×4 + 1×5 = 22`.
Doctor gaps and workload imbalance are zero. The reversed starting order scores 38.
The exact test checks all 720 feasible permutations and requires B&B to certify
the same optimum. A separate test loads the committed JSON through the app codec.

## Remaining team integration

- Amine connects the lab runner, tuning, CSV and charts to these repository methods,
  supplies the actual input snapshot/settings and records failures that produce no result.
- Aymane adds `ExperimentRepositoryJdbcIT` to any explicit CI test selection.
- Youness uses the stored schedule histories to reopen past curves.

Run all PostgreSQL tests on a Docker-enabled machine with
`sh mvnw -pl scheduler-persistence -am -Ppersistence-it verify`.
In this workspace, the four JDBC suites passed on an isolated native PostgreSQL
server. The real migration script passed V002→V003 upgrade, data preservation,
replay and checksum checks. Docker authentication is still required to run
`MigrationIT` and certify the Testcontainers execution.
