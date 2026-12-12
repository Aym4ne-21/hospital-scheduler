package com.hospitalscheduler.optimization.greedy;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.*;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** One constructive pass; each finalized unlocked request counts as one iteration. */
public final class GreedyOptimizer implements Optimizer {
    private final GreedyScheduleConstructor constructor;

    public GreedyOptimizer(GreedyScheduleConstructor constructor) {
        this.constructor = Objects.requireNonNull(constructor);
    }

    @Override
    public String getName() {
        return "Greedy";
    }

    @Override
    public OptimizationResult optimize(OptimizationRequest request, ProgressListener listener) {
        Objects.requireNonNull(request);
        Objects.requireNonNull(listener);
        constructor.validateSeed(request.problem(), request.initialSchedule());
        OptimizationRunTracker tracker = OptimizationRunTracker.start(UUID.randomUUID(), request.runControl(),
                request.initialSchedule(), request.fitnessEvaluator().evaluate(request.problem(), request.initialSchedule()), listener);
        RunCallbacks callbacks = new RunCallbacks(request, tracker);
        if (callbacks.checkpoint()) {
            constructor.construct(request.problem(), request.fitnessEvaluator(), request.initialSchedule(),
                    request.lockedRequestIds(), callbacks);
        }
        OptimizationStatus status = tracker.bestFitness().hardViolations() == 0
                ? OptimizationStatus.FEASIBLE : OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND;
        return tracker.finish(status, callbacks.reason.orElse(StoppingPolicy.StopReason.COMPLETED));
    }

    private static final class RunCallbacks implements GreedyScheduleConstructor.Callbacks {
        private final OptimizationRequest request;
        private final OptimizationRunTracker tracker;
        private Optional<StoppingPolicy.StopReason> reason = Optional.empty();

        private RunCallbacks(OptimizationRequest request, OptimizationRunTracker tracker) {
            this.request = request;
            this.tracker = tracker;
        }

        @Override
        public boolean checkpoint() {
            if (reason.isPresent()) {
                return false;
            }
            reason = limits();
            if (reason.isPresent()) {
                return false;
            }
            if (Thread.currentThread().isInterrupted()) {
                reason = Optional.of(StoppingPolicy.StopReason.INTERRUPTED);
                return false;
            }
            try {
                boolean proceed = request.runControl().checkpoint();
                if (Thread.currentThread().isInterrupted()) {
                    reason = Optional.of(StoppingPolicy.StopReason.INTERRUPTED);
                } else if (!proceed) {
                    reason = Optional.of(StoppingPolicy.StopReason.CANCELLED);
                } else {
                    reason = limits();
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                reason = Optional.of(StoppingPolicy.StopReason.INTERRUPTED);
            }
            return reason.isEmpty();
        }

        private Optional<StoppingPolicy.StopReason> limits() {
            return request.stoppingPolicy().stopReason(tracker.completedIterations(),
                    tracker.lastImprovementIteration(), request.runControl().activeTime());
        }

        @Override
        public void evaluated(Schedule candidate, FitnessBreakdown fitness) {
            tracker.recordEvaluation(candidate, fitness);
        }

        @Override
        public void completedPlacement() {
            tracker.completeIteration();
        }
    }
}
