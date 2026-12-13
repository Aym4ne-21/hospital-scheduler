package com.hospitalscheduler.optimization.common;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.config.*;

/** (hard violations, changed assignments, bounded base-cost tie-break), for arbitrary finite weights. */
public final class NormalizedStabilityEvaluator implements FitnessEvaluator {
    private final OptimizationProblem problem;
    private final OptimizationConfiguration.Weights weights;
    private final StabilityObjective objective;
    private final DefaultFitnessEvaluator delegate;
    private final Schedule reference;

    public NormalizedStabilityEvaluator(OptimizationProblem problem, OptimizationConfiguration.Weights weights,
                                        StabilityObjective objective) {
        this.problem = problem;
        this.weights = weights;
        this.objective = objective;
        delegate = new DefaultFitnessEvaluator(weights.waiting(), weights.idle(), weights.load());
        reference = objective.schedule(problem);
    }

    public boolean matches(OptimizationProblem problem, OptimizationConfiguration.Weights weights, StabilityObjective objective) {
        return this.problem == problem && this.weights.equals(weights) && this.objective.equals(objective);
    }

    public FitnessBreakdown rawFitness(OptimizationProblem problem, Schedule schedule) {
        if (this.problem != problem) throw new IllegalArgumentException("Objective belongs to another problem");
        return delegate.evaluate(problem, schedule);
    }

    @Override public FitnessBreakdown evaluate(OptimizationProblem problem, Schedule schedule) {
        FitnessBreakdown raw = rawFitness(problem, schedule);
        long changes = ScheduleChanges.changedRequestIds(reference, schedule).size();
        // The soft term is below 0.5, so it cannot outweigh a single changed booking.
        double bounded = .5 * (raw.softCost() / (1 + raw.softCost()));
        return new FitnessBreakdown(raw.hardViolations(), changes + bounded, raw.violationDetails());
    }
}
