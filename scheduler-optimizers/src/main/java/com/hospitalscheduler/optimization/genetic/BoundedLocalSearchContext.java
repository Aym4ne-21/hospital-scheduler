package com.hospitalscheduler.optimization.genetic;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.common.EvaluatedSchedule;
import java.util.*;
import java.util.random.RandomGenerator;

final class BoundedLocalSearchContext implements LocalSearchContext {
    private final OptimizationRequest request;
    private final Neighborhood neighborhood;
    private final RandomGenerator random;
    private final OptimizationRunTracker tracker;
    private final long maxEvaluations;
    private long evaluations;
    private Optional<StoppingPolicy.StopReason> reason = Optional.empty();

    BoundedLocalSearchContext(OptimizationRequest request, Neighborhood neighborhood, RandomGenerator random,
                              OptimizationRunTracker tracker, long maxEvaluations) {
        this.request = Objects.requireNonNull(request); this.neighborhood = Objects.requireNonNull(neighborhood);
        this.random = Objects.requireNonNull(random); this.tracker = Objects.requireNonNull(tracker);
        if (maxEvaluations < 0) throw new IllegalArgumentException("Local evaluation quota must be nonnegative");
        this.maxEvaluations = maxEvaluations;
    }
    @Override public OptimizationProblem problem() { return request.problem(); }
    @Override public Set<Long> lockedRequestIds() { return request.lockedRequestIds(); }
    @Override public Neighborhood neighborhood() { return neighborhood; }
    @Override public RandomGenerator random() { return random; }
    @Override public long evaluationCount() { return evaluations; }
    @Override public Optional<StoppingPolicy.StopReason> stopReason() { return reason; }

    @Override public boolean checkpoint() {
        if (reason.isPresent()) return false;
        reason = limits();
        if (reason.isPresent()) return false;
        if (Thread.currentThread().isInterrupted()) { reason = Optional.of(StoppingPolicy.StopReason.INTERRUPTED); return false; }
        if (evaluations >= maxEvaluations) return false;
        try {
            boolean proceed = request.runControl().checkpoint();
            if (Thread.currentThread().isInterrupted()) reason = Optional.of(StoppingPolicy.StopReason.INTERRUPTED);
            else if (!proceed) reason = Optional.of(StoppingPolicy.StopReason.CANCELLED);
            else reason = limits();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); reason = Optional.of(StoppingPolicy.StopReason.INTERRUPTED);
        }
        return reason.isEmpty();
    }
    private Optional<StoppingPolicy.StopReason> limits() {
        return request.stoppingPolicy().stopReason(tracker.completedIterations(), tracker.lastImprovementIteration(), request.runControl().activeTime());
    }

    @Override public Optional<EvaluatedSchedule> evaluate(Schedule candidate) {
        if (!checkpoint()) return Optional.empty();
        validate(candidate);
        if (!checkpoint()) return Optional.empty();
        FitnessBreakdown fitness = request.fitnessEvaluator().evaluate(problem(), candidate);
        evaluations++;
        tracker.recordEvaluation(candidate, fitness);
        // An evaluation cannot be preempted; retain it even if its call crossed a deadline.
        return Optional.of(new EvaluatedSchedule(candidate, fitness));
    }
    private void validate(Schedule candidate) {
        if (!ScheduleCompletenessValidator.isComplete(problem(), candidate)) throw new IllegalArgumentException("Local candidate must be complete");
        ScheduleReferenceValidator.validate(problem(), candidate.getAppointments());
        neighborhood.enumerate(problem(), candidate, lockedRequestIds(), () -> false);
        Map<Long, Appointment> original = new HashMap<>();
        request.initialSchedule().getAppointments().forEach(a -> original.put(a.getRequest().getId(), a));
        for (Appointment a : candidate.getAppointments()) {
            if (!lockedRequestIds().contains(a.getRequest().getId())) continue;
            Appointment old = original.get(a.getRequest().getId());
            if (a.getDoctor().getId() != old.getDoctor().getId() || a.getRoom().getId() != old.getRoom().getId()
                    || !a.getTimeSlot().getStart().equals(old.getTimeSlot().getStart())
                    || !a.getTimeSlot().getEnd().equals(old.getTimeSlot().getEnd())) throw new IllegalArgumentException("Local candidate changes a locked assignment");
        }
    }
}
