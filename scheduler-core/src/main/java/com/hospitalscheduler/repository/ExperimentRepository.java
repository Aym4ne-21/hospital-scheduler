package com.hospitalscheduler.repository;

import java.util.List;
import java.util.Optional;

/** Associates immutable saved optimizer results with their experiment and frozen input. */
public interface ExperimentRepository {
    ExperimentSnapshot.Stored save(ExperimentSnapshot experiment);
    Optional<ExperimentSnapshot.Stored> load(String code);
    List<ExperimentSnapshot.Summary> summarize(String code);
}
