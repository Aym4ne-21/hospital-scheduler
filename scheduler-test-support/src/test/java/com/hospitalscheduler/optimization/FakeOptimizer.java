package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Schedule;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

final class FakeOptimizer implements Optimizer {
    private final List<List<Schedule>> batches;

    FakeOptimizer(List<List<Schedule>> batches) {
        this.batches = batches.stream().map(List::copyOf).toList();
    }

    @Override
    public String getName() {
        return "Fake Optimizer";
    }

    @Override
    public OptimizationResult optimize(OptimizationRequest request, ProgressListener listener) {
        Objects.requireNonNull(listener);
        Schedule initial = request.initialSchedule();
        OptimizationProblem problem = request.problem();
        FitnessEvaluator evaluator = request.fitnessEvaluator();
        var policy = request.stoppingPolicy();
        RunControl control = request.runControl();
        var tracker = OptimizationRunTracker.start(UUID.randomUUID(), control, initial,
                evaluator.evaluate(problem, initial), listener);

        try {
            Optional<StoppingPolicy.StopReason> stop = checkStop(policy, control, tracker);
            if (stop.isPresent()) {
                return finish(tracker, stop.get());
            }
            for (List<Schedule> batch : batches) {
                for (Schedule candidate : batch) {
                    stop = checkStop(policy, control, tracker);
                    if (stop.isPresent()) {
                        return finish(tracker, stop.get());
                    }
                    validateCandidate(request, candidate);
                    tracker.recordEvaluation(candidate, evaluator.evaluate(problem, candidate));
                }
                tracker.completeIteration();
                stop = checkStop(policy, control, tracker);
                if (stop.isPresent()) {
                    return finish(tracker, stop.get());
                }
            }
            return finish(tracker, StoppingPolicy.StopReason.COMPLETED);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return finish(tracker, StoppingPolicy.StopReason.INTERRUPTED);
        }
    }

    private static OptimizationResult finish(OptimizationRunTracker tracker, StoppingPolicy.StopReason reason) {
        // The fake never certifies optimality or infeasibility. Derive status from the retained best.
        var status = tracker.bestFitness().hardViolations() == 0
                ? OptimizationStatus.FEASIBLE : OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND;
        return tracker.finish(status, reason);
    }

    private static Optional<StoppingPolicy.StopReason> checkStop(StoppingPolicy policy, RunControl control, OptimizationRunTracker tracker)
            throws InterruptedException {
        Optional<StoppingPolicy.StopReason> limit = policy.stopReason(
                tracker.completedIterations(), tracker.lastImprovementIteration(), control.activeTime());
        if (limit.isPresent()) {
            return limit;
        }
        if (Thread.currentThread().isInterrupted()) {
            return Optional.of(StoppingPolicy.StopReason.INTERRUPTED);
        }
        boolean continueRun = control.checkpoint();
        if (Thread.currentThread().isInterrupted()) {
            return Optional.of(StoppingPolicy.StopReason.INTERRUPTED);
        }
        if (!continueRun) {
            return Optional.of(StoppingPolicy.StopReason.CANCELLED);
        }
        return policy.stopReason(tracker.completedIterations(), tracker.lastImprovementIteration(), control.activeTime());
    }

    private static void validateCandidate(OptimizationRequest request, Schedule candidate) {
        if (!ScheduleCompletenessValidator.isComplete(request.problem(), candidate)) {
            throw new IllegalArgumentException("Candidate must cover exactly the problem requests");
        }
        for (var original : request.initialSchedule().getAppointments()) {
            long id = original.getRequest().getId();
            if (!request.lockedRequestIds().contains(id)) {
                continue;
            }
            var assignment = candidate.getAppointments().stream()
                    .filter(value -> value.getRequest().getId() == id).findFirst().orElseThrow();
            if (original.getDoctor().getId() != assignment.getDoctor().getId()
                    || original.getRoom().getId() != assignment.getRoom().getId()
                    || !original.getTimeSlot().getStart().equals(assignment.getTimeSlot().getStart())
                    || !original.getTimeSlot().getEnd().equals(assignment.getTimeSlot().getEnd())) {
                throw new IllegalArgumentException("Candidate alters locked request: " + id);
            }
        }
    }
}
