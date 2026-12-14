package com.hospitalscheduler.optimization.genetic;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.common.EvaluatedSchedule;
import java.util.Optional;
import java.util.Set;
import java.util.random.RandomGenerator;

/** Worker-confined view of a parent run. Local search never advances parent iterations. */
public interface LocalSearchContext {
    OptimizationProblem problem();
    Set<Long> lockedRequestIds();
    Neighborhood neighborhood();
    RandomGenerator random();
    boolean checkpoint();
    Optional<EvaluatedSchedule> evaluate(Schedule candidate);
    long evaluationCount();
    Optional<StoppingPolicy.StopReason> stopReason();

    /** Tracker must belong to request and already contain its baseline evaluation. */
    static LocalSearchContext bounded(OptimizationRequest request, Neighborhood neighborhood,
                                      RandomGenerator random, OptimizationRunTracker tracker,
                                      long maxEvaluations) {
        return new BoundedLocalSearchContext(request, neighborhood, random, tracker, maxEvaluations);
    }
}
