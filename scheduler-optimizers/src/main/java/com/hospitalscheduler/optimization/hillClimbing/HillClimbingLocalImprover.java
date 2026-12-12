package com.hospitalscheduler.optimization.hillClimbing;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.MoveDescriptor;
import com.hospitalscheduler.optimization.common.EvaluatedSchedule;
import com.hospitalscheduler.optimization.genetic.LocalImprover;
import com.hospitalscheduler.optimization.genetic.LocalSearchContext;
import com.hospitalscheduler.optimization.hillClimbing.HillClimbingOptimizer.SelectionStrategy;

import java.util.Iterator;
import java.util.Objects;
import java.util.Optional;

public final class HillClimbingLocalImprover implements LocalImprover {

    private static final int DEFAULT_MAX_STEPS = 5;

    private final SelectionStrategy strategy;
    private final int maxSteps;

    public HillClimbingLocalImprover() {
        this(SelectionStrategy.FIRST_IMPROVEMENT, DEFAULT_MAX_STEPS);
    }

    public HillClimbingLocalImprover(SelectionStrategy strategy, int maxSteps) {
        if (maxSteps < 0) {
            throw new IllegalArgumentException("maxSteps must be nonnegative");
        }
        this.strategy = Objects.requireNonNull(strategy, "Selection strategy cannot be null");
        this.maxSteps = maxSteps;
    }

    @Override
    public EvaluatedSchedule improve(EvaluatedSchedule initial, LocalSearchContext context) {
        Objects.requireNonNull(initial, "Initial evaluated schedule cannot be null");
        Objects.requireNonNull(context, "Local search context cannot be null");

        EvaluatedSchedule current = initial;

        for (int step = 0; step < maxSteps; step++) {
            if (!context.checkpoint()) {
                break;
            }

            EvaluatedSchedule bestNeighbor = current;
            Iterator<MoveDescriptor> moves = context.neighborhood().enumerate(
                    context.problem(),
                    current.schedule(),
                    context.lockedRequestIds(),
                    context::checkpoint
            );

            while (moves.hasNext()) {
                MoveDescriptor move = moves.next();
                Schedule candidate = move.applyTo(
                        current.schedule(), context.problem(), context.lockedRequestIds());

                Optional<EvaluatedSchedule> scored = context.evaluate(candidate);
                if (scored.isEmpty()) {
                    return bestNeighbor;
                }

                EvaluatedSchedule evaluated = scored.get();
                if (evaluated.fitness().isBetterThan(bestNeighbor.fitness())) {
                    bestNeighbor = evaluated;
                    if (strategy == SelectionStrategy.FIRST_IMPROVEMENT) {
                        break;
                    }
                }
            }

            if (bestNeighbor == current) {
                break;
            }
            current = bestNeighbor;
        }

        return current;
    }
}