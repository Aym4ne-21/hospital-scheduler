package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Schedule;

import java.util.Objects;
import java.util.Set;

public record OptimizationRequest(
        OptimizationProblem problem,
        OptimizationParameters parameters,
        FitnessEvaluator fitnessEvaluator,
        Schedule initialSchedule,
        Set<Long> lockedRequestIds,
        StoppingPolicy stoppingPolicy,
        RunControl runControl
) {
    public OptimizationRequest {
        Objects.requireNonNull(problem);
        Objects.requireNonNull(parameters);
        Objects.requireNonNull(fitnessEvaluator);
        Objects.requireNonNull(initialSchedule);
        lockedRequestIds = Set.copyOf(lockedRequestIds);
        Objects.requireNonNull(stoppingPolicy);
        Objects.requireNonNull(runControl);
        OptimizationProblemValidator.validate(problem);
        if (!ScheduleCompletenessValidator.isComplete(problem, initialSchedule)) {
            throw new IllegalArgumentException("Initial schedule must cover exactly the problem requests");
        }
        Set<Long> requestIds = problem.getRequests().stream()
                .map(request -> request.getId()).collect(java.util.stream.Collectors.toSet());
        if (!requestIds.containsAll(lockedRequestIds)) {
            throw new IllegalArgumentException("Locked IDs must belong to the problem and initial schedule");
        }
        if (parameters.maxIterations() != stoppingPolicy.maxIterations()) {
            throw new IllegalArgumentException("Parameter and policy iteration limits must match");
        }
    }
}
