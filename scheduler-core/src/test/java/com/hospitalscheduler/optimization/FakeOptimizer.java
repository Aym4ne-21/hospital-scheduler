package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Schedule;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Supplier;

final class FakeOptimizer implements Optimizer {
    private final List<List<Schedule>> batches;
    private final FitnessEvaluator evaluator;
    private final Optional<Duration> maxActiveTime;
    private final OptionalInt maxStagnantIterations;
    private final Supplier<RunControl> controlFactory;

    FakeOptimizer(List<List<Schedule>> batches, FitnessEvaluator evaluator, Optional<Duration> maxActiveTime,
                  OptionalInt maxStagnantIterations, Supplier<RunControl> controlFactory) {
        this.batches = batches.stream().map(List::copyOf).toList();
        this.evaluator = evaluator;
        this.maxActiveTime = maxActiveTime;
        this.maxStagnantIterations = maxStagnantIterations;
        this.controlFactory = controlFactory;
    }

    @Override
    public String getName() {
        return "Fake Optimizer";
    }

    @Override
    public OptimizationResult optimize(OptimizationRequest request, ProgressListener listener) {
        Objects.requireNonNull(listener);
        Schedule initial = request.initialSchedule()
                .orElseThrow(() -> new IllegalArgumentException("An initial schedule is required"));
        OptimizationProblem problem = request.problem();
        if (!ScheduleCompletenessValidator.isComplete(problem, initial)) {
            throw new IllegalArgumentException("The initial schedule must cover exactly the problem requests");
        }

        var policy = new StoppingPolicy(request.parameters().maxIterations(), maxActiveTime, maxStagnantIterations);
        RunControl control = controlFactory.get();
        var tracker = OptimizationRunTracker.start(UUID.randomUUID(), control, initial,
                evaluator.evaluate(problem, initial), listener);

        try {
            Optional<String> stop = checkStop(policy, control, tracker);
            if (stop.isPresent()) {
                return tracker.finish(stop.get());
            }
            for (List<Schedule> batch : batches) {
                for (Schedule candidate : batch) {
                    stop = checkStop(policy, control, tracker);
                    if (stop.isPresent()) {
                        return tracker.finish(stop.get());
                    }
                    tracker.recordEvaluation(candidate, evaluator.evaluate(problem, candidate));
                }
                tracker.completeIteration();
                stop = checkStop(policy, control, tracker);
                if (stop.isPresent()) {
                    return tracker.finish(stop.get());
                }
            }
            return tracker.finish("COMPLETED");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return tracker.finish("CANCELLED");
        }
    }

    private static Optional<String> checkStop(StoppingPolicy policy, RunControl control, OptimizationRunTracker tracker)
            throws InterruptedException {
        Optional<StoppingPolicy.StopReason> limit = policy.stopReason(
                tracker.completedIterations(), tracker.lastImprovementIteration(), control.activeTime());
        if (limit.isPresent()) {
            return limit.map(Enum::name);
        }
        if (!control.checkpoint()) {
            return Optional.of("CANCELLED");
        }
        return policy.stopReason(tracker.completedIterations(), tracker.lastImprovementIteration(), control.activeTime())
                .map(Enum::name);
    }
}
