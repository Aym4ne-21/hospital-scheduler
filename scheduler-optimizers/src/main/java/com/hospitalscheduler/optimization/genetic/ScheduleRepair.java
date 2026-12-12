package com.hospitalscheduler.optimization.genetic;

import com.hospitalscheduler.optimization.common.EvaluatedSchedule;

/** Sampled, bounded repair; failure retains the best complete individual and its diagnostics. */
final class ScheduleRepair {
    private ScheduleRepair() { }
    static EvaluatedSchedule repair(EvaluatedSchedule initial, LocalSearchContext context, int attempts, int samplingAttempts) {
        EvaluatedSchedule best = initial;
        for (int i = 0; i < attempts && best.fitness().hardViolations() > 0 && context.checkpoint(); i++) {
            var candidate = GeneticOperators.mutate(best.schedule(), context, samplingAttempts);
            if (candidate == best.schedule()) continue;
            var evaluated = context.evaluate(candidate);
            if (evaluated.isEmpty()) break;
            if (evaluated.get().fitness().isBetterThan(best.fitness())) best = evaluated.get();
        }
        return best;
    }
}
