package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Schedule;

import java.util.Objects;
import java.util.Optional;

public record OptimizationRequest(
        OptimizationProblem problem,
        OptimizationParameters parameters,
        Optional<Schedule> initialSchedule
) {
    public OptimizationRequest {
        Objects.requireNonNull(problem);
        Objects.requireNonNull(parameters);
        Objects.requireNonNull(initialSchedule);
    }

    public OptimizationRequest(OptimizationProblem problem, OptimizationParameters parameters) {
        this(problem, parameters, Optional.empty());
    }

    public OptimizationRequest(OptimizationProblem problem, OptimizationParameters parameters, Schedule initialSchedule) {
        this(problem, parameters, Optional.of(initialSchedule));
    }
}
