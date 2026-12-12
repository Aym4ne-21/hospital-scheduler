package com.hospitalscheduler.optimization.genetic;

import com.hospitalscheduler.optimization.common.EvaluatedSchedule;

/** Improves an already-scored child using only evaluations charged to the supplied context. */
@FunctionalInterface
public interface LocalImprover {
    EvaluatedSchedule improve(EvaluatedSchedule initial, LocalSearchContext context);
}
