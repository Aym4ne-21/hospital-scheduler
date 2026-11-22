package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Schedule;
import java.util.Objects;

public class DefaultFitnessEvaluator implements FitnessEvaluator {

    @Override
    public FitnessBreakdown evaluate(OptimizationProblem problem, Schedule schedule) {
        Objects.requireNonNull(problem, "Optimization problem cannot be null");
        Objects.requireNonNull(schedule, "Schedule cannot be null");

        // TODO (TDD Red phase): this return is meant just to cause tests fail before implementation
        return new FitnessBreakdown(0, 0.0);
    }
}