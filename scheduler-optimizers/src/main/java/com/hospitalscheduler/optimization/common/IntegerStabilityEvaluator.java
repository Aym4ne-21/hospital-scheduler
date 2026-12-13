package com.hospitalscheduler.optimization.common;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.config.*;
import java.math.BigInteger;
import java.time.*;
import java.util.*;

/** Exact restricted (H,C,S) encoding; composition keeps B&B on its safe zero lower bound. */
public final class IntegerStabilityEvaluator implements FitnessEvaluator {
    private final OptimizationProblem problem;
    private final OptimizationConfiguration.Weights weights;
    private final StabilityObjective objective;
    private final DefaultFitnessEvaluator delegate;
    private final Schedule reference;
    private final Neighborhood neighborhood;

    public IntegerStabilityEvaluator(OptimizationProblem problem, OptimizationConfiguration.Weights weights, StabilityObjective objective) {
        this.problem = Objects.requireNonNull(problem); this.weights = Objects.requireNonNull(weights); this.objective = Objects.requireNonNull(objective);
        if (softBound(problem, objective.monday(), weights) != objective.softBound()) throw new IllegalArgumentException("Stability bound differs from the supplied problem");
        reference = objective.schedule(problem); neighborhood = new Neighborhood(objective.monday());
        delegate = new DefaultFitnessEvaluator(weights.waiting(), weights.idle(), 0);
    }
    public static void validateWeights(OptimizationConfiguration.Weights weights) {
        if (weights.load() != 0) throw new IllegalArgumentException("Exact stability requires zero workload weight");
        for (double value : new double[]{weights.waiting(), weights.idle()})
            if (value != Math.rint(value) || value > StabilityObjective.MAX_EXACT)
                throw new IllegalArgumentException("Exact stability requires bounded nonnegative integer waiting/idle weights");
    }
    /** B = 672*w_wait*sum(max(urgency,0)) + 672*w_idle*numberOfWorkingShifts. */
    public static long softBound(OptimizationProblem problem, LocalDate monday, OptimizationConfiguration.Weights weights) {
        validateWeights(weights); OptimizationProblemValidator.validate(problem);
        com.hospitalscheduler.repository.HospitalWeek.requireMonday(monday);
        BigInteger urgency = BigInteger.ZERO; long shifts = 0;
        for (AppointmentRequest q : problem.getRequests()) {
            if (q.getDurationMinutes() % 15 != 0 || q.getDurationMinutes() > 10080) throw new IllegalArgumentException("Duration must fit weekly grid");
            windows(q.getAvailableSlots(), monday); urgency = urgency.add(BigInteger.valueOf(Math.max(0, q.getUrgency())));
        }
        for (Doctor doctor : problem.getDoctors()) {
            windows(doctor.getWorkingHours(), monday); windows(doctor.getUnavailableSlots(), monday);
            shifts = Math.addExact(shifts, doctor.getWorkingHours().size());
        }
        BigInteger bound = urgency.multiply(BigInteger.valueOf((long) weights.waiting()))
                .add(BigInteger.valueOf(shifts).multiply(BigInteger.valueOf((long) weights.idle()))).multiply(BigInteger.valueOf(672));
        if (bound.compareTo(BigInteger.valueOf(StabilityObjective.MAX_EXACT - 1)) > 0) throw new IllegalArgumentException("Soft bound exceeds exact integer range");
        return bound.longValueExact();
    }
    private static void windows(List<TimeSlot> slots, LocalDate monday) {
        for (TimeSlot slot : slots) {
            if (!QuarterHourGrid.isAligned(slot.getStart()) || !QuarterHourGrid.isAligned(slot.getEnd())
                    || slot.getStart().isBefore(monday.atStartOfDay()) || slot.getEnd().isAfter(monday.plusWeeks(1).atStartOfDay()))
                throw new IllegalArgumentException("Exact stability requires clipped weekly quarter-hour windows");
        }
    }
    public boolean matches(OptimizationProblem problem, OptimizationConfiguration.Weights weights, StabilityObjective objective) {
        return this.problem == problem && this.weights.equals(weights) && this.objective.equals(objective);
    }
    public FitnessBreakdown rawFitness(OptimizationProblem problem, Schedule candidate) {
        if (this.problem != problem) throw new IllegalArgumentException("Stability evaluator belongs to another problem snapshot");
        ScheduleReferenceValidator.validate(problem, candidate.getAppointments());
        neighborhood.enumerate(problem, candidate, Set.of(), () -> false);
        FitnessBreakdown raw = delegate.evaluate(problem, candidate);
        if (raw.softCost() != Math.rint(raw.softCost()) || raw.softCost() > objective.softBound())
            throw new IllegalArgumentException("Base cost violates the exact stability bound");
        return raw;
    }
    @Override public FitnessBreakdown evaluate(OptimizationProblem problem, Schedule candidate) {
        FitnessBreakdown raw = rawFitness(problem, candidate);
        long changes = ScheduleChanges.changedRequestIds(reference, candidate).size();
        long encoded = Math.addExact(Math.multiplyExact(objective.softBound() + 1, changes), (long) raw.softCost());
        return new FitnessBreakdown(raw.hardViolations(), encoded, raw.violationDetails());
    }
}
