package com.hospitalscheduler.service;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.common.EvaluatedSchedule;
import java.time.LocalDate;
import java.util.*;

/** Immutable scheduling actions; JavaFX dispatch and database confirmation belong to their adapters. */
public final class ScheduleService {
    private final Neighborhood neighborhood;
    private final FitnessEvaluator evaluator;
    public ScheduleService(LocalDate monday, FitnessEvaluator evaluator) {
        neighborhood = new Neighborhood(monday); this.evaluator = Objects.requireNonNull(evaluator);
    }
    public record State(EvaluatedSchedule evaluated, Set<Long> lockedRequestIds) {
        public State { Objects.requireNonNull(evaluated); lockedRequestIds = Set.copyOf(lockedRequestIds); }
        public Schedule schedule() { return evaluated.schedule(); }
    }
    public State evaluate(OptimizationProblem problem, Schedule schedule, Set<Long> locks) {
        Set<Long> snapshot = Set.copyOf(locks);
        validate(problem, schedule, snapshot);
        return new State(new EvaluatedSchedule(schedule, evaluator.evaluate(problem, schedule)), snapshot);
    }
    /** Conflicting candidates remain editable; structural invalidity and moves of locked requests are rejected. */
    public State edit(OptimizationProblem problem, State state, MoveDescriptor move) {
        // Validate supplied state without trusting its cached fitness or silently remapping stale entities.
        validate(problem, state.schedule(), state.lockedRequestIds());
        return evaluate(problem, move.applyTo(state.schedule(), problem, state.lockedRequestIds()), state.lockedRequestIds());
    }
    public State withLock(OptimizationProblem problem, State state, long requestId, boolean locked) {
        validate(problem, state.schedule(), state.lockedRequestIds());
        if (state.schedule().getAppointments().stream().noneMatch(a -> a.getRequest().getId() == requestId))
            throw new IllegalArgumentException("Unknown request: " + requestId);
        Set<Long> locks = new HashSet<>(state.lockedRequestIds());
        if (locked) locks.add(requestId); else locks.remove(requestId);
        if (locked) SchedulingInputs.locks(problem, state.schedule(), locks);
        return evaluate(problem, state.schedule(), locks);
    }
    /** Local precondition only; no transaction, confirmation or replacement is performed. */
    public EvaluatedSchedule requireFeasibleForConfirmation(OptimizationProblem problem, State state) {
        State refreshed = evaluate(problem, state.schedule(), state.lockedRequestIds());
        if (refreshed.evaluated().fitness().hardViolations() != 0)
            throw new IllegalStateException("A timetable with hard violations cannot be confirmed");
        return refreshed.evaluated();
    }
    private void validate(OptimizationProblem problem, Schedule schedule, Set<Long> locks) {
        OptimizationProblemValidator.validate(problem);
        ScheduleReferenceValidator.validate(problem, schedule.getAppointments());
        neighborhood.enumerate(problem, schedule, locks, () -> false);
    }

}
