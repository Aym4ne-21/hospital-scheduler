package com.hospitalscheduler.optimization.common;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.FitnessBreakdown;
import java.util.Objects;

/** A candidate and the fitness computed for that exact candidate under the current run. */
public record EvaluatedSchedule(Schedule schedule, FitnessBreakdown fitness) {
    public EvaluatedSchedule {
        Objects.requireNonNull(schedule);
        Objects.requireNonNull(fitness);
    }
}
