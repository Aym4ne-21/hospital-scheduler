package com.hospitalscheduler.service;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.config.OptimizationConfiguration;
import com.hospitalscheduler.optimization.config.OptimizationConfigurationCodec;
import com.hospitalscheduler.optimization.config.StabilityObjective;
import com.hospitalscheduler.optimization.common.IntegerStabilityEvaluator;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import com.hospitalscheduler.repository.*;
import com.hospitalscheduler.persistence.CoreModelMapper;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/** Replanning from current assignments with base fitness or restricted exact-integer stability. */
public final class ReschedulingService {
    private final LocalDate monday;
    public ReschedulingService(LocalDate monday) { HospitalWeek.requireMonday(monday); this.monday = monday; }

    public record PreparedRescheduling(ScheduleSnapshot.Stored source, Schedule reference,
                                      OptimizationService.PreparedSchedule prepared) {
        public PreparedRescheduling {
            Objects.requireNonNull(source); Objects.requireNonNull(reference); Objects.requireNonNull(prepared);
            if (!source.snapshot().startsOn().equals(prepared.week().startsOn())
                    || !source.snapshot().hospitalCode().equals(prepared.week().hospital().code()))
                throw new IllegalArgumentException("Source and updated hospital week differ");
            Set<Long> storedLocks = source.snapshot().assignments().stream().filter(ScheduleSnapshot.Assignment::locked)
                    .map(ScheduleSnapshot.Assignment::requestId).collect(Collectors.toSet());
            var assignments = new CoreModelMapper().toAssignments(reference, prepared.week().hospital().timeZone(), storedLocks);
            if (!new HashSet<>(assignments).equals(new HashSet<>(source.snapshot().assignments())))
                throw new IllegalArgumentException("Reference must preserve the complete source assignments");
        }
    }
    public record Diagnostics(FitnessBreakdown before, FitnessBreakdown after, Set<Long> changedRequestIds) {
        public Diagnostics { Objects.requireNonNull(before); Objects.requireNonNull(after); changedRequestIds = Collections.unmodifiableSet(new TreeSet<>(changedRequestIds)); }
        public long changedCount() { return changedRequestIds.size(); }
        /** Reporting comparison only: this does not change optimizer fitness or persisted scores. */
        public int compareStability(Diagnostics other) {
            int hard = Integer.compare(after.hardViolations(), other.after.hardViolations());
            if (hard != 0) return hard;
            int changes = Long.compare(changedCount(), other.changedCount());
            if (changes != 0) return changes;
            return after.isBetterThan(other.after) ? -1 : other.after.isBetterThan(after) ? 1 : 0;
        }
    }

    /** Retains old triplets, remaps canonical data, and uses the shared scaffold only for new requests. */
    public Schedule prepareInitialSchedule(OptimizationProblem updatedProblem, Schedule previousSchedule, Set<Long> lockedRequestIds) {
        OptimizationProblemValidator.validate(updatedProblem);
        Set<Long> locks = Set.copyOf(lockedRequestIds);
        Schedule retained = SchedulingInputs.canonicalReferences(previousSchedule, updatedProblem);
        Schedule complete = new GreedyScheduleConstructor(monday).createSeed(updatedProblem, retained.getAppointments());
        SchedulingInputs.locks(updatedProblem, complete, locks);
        new Neighborhood(monday).enumerate(updatedProblem, complete, locks, () -> false);
        return complete;
    }
    /** Updated absence/urgent-request data must be saved and reloaded through the existing editor/repository first. */
    public PreparedRescheduling prepare(DefaultOptimizationService optimization, ScheduleSnapshot.Stored source, Set<Long> additionalLocks) {
        Objects.requireNonNull(source);
        if (!source.snapshot().startsOn().equals(monday)) throw new IllegalArgumentException("Source belongs to another week");
        if (source.status() != ScheduleSnapshot.Status.CONFIRMED && source.status() != ScheduleSnapshot.Status.CANDIDATE)
            throw new IllegalArgumentException("Rescheduling requires a completed current timetable");
        var prepared = optimization.prepareRescheduling(source, additionalLocks);
        Set<Long> oldIds = source.snapshot().assignments().stream().map(ScheduleSnapshot.Assignment::requestId).collect(Collectors.toSet());
        Schedule reference = new Schedule(prepared.initialSchedule().getAppointments().stream().filter(a -> oldIds.contains(a.getRequest().getId())).toList());
        return new PreparedRescheduling(source, reference, prepared);
    }
    /** Explicit opt-in to (H,S) execution while Amine's approved (H,C,S) representation is pending. */
    public OptimizationService.ExecutionPlan planBaseFitness(DefaultOptimizationService optimization, PreparedRescheduling prepared,
                                                            String candidateCode, OptimizationConfiguration config) {
        if (config.stability().isPresent()) throw new IllegalArgumentException("Use planStability for the stability objective");
        if (prepared.source().snapshot().code().equals(candidateCode)) throw new IllegalArgumentException("Use a new candidate code; preserve the source version");
        return optimization.plan(prepared.prepared(), optimization.settings(prepared.prepared(), candidateCode, config));
    }
    /** Exact (H,C,S) mode for verified comparison-based engines; source reference is captured here. */
    public OptimizationService.ExecutionPlan planStability(DefaultOptimizationService optimization, PreparedRescheduling prepared,
                                                          String candidateCode, OptimizationConfiguration baseConfig) {
        if (baseConfig.stability().isPresent()) throw new IllegalArgumentException("Supply base settings; the source reference is captured automatically");
        if (prepared.source().snapshot().code().equals(candidateCode)) throw new IllegalArgumentException("Use a distinct candidate code");
        var objective = objective(prepared, IntegerStabilityEvaluator.softBound(prepared.prepared().problem(), monday, baseConfig.weights()));
        var config = new OptimizationConfiguration(baseConfig.algorithmId(), baseConfig.seed(), baseConfig.maxIterations(), baseConfig.maxActiveTime(),
                baseConfig.maxStagnantIterations(), baseConfig.weights(), baseConfig.initialization(), baseConfig.engineConfigJson(), Optional.of(objective));
        return optimization.plan(prepared.prepared(), optimization.settings(prepared.prepared(), candidateCode, config));
    }
    private StabilityObjective objective(PreparedRescheduling prepared, long bound) {
        var reference = prepared.reference().getAppointments().stream().map(a -> new StabilityObjective.Reference(a.getRequest().getId(),
                a.getDoctor().getId(), a.getRoom().getId(), a.getTimeSlot().getStart())).toList();
        return new StabilityObjective(prepared.source().id(), prepared.source().snapshot().code(), monday, bound, reference);
    }
    /** Uses the same ExecutionPlan with RunManager.submit(plan.optimizer(), plan::request, listener). */
    public Diagnostics diagnostics(PreparedRescheduling prepared, OptimizationService.CompletedRun completed) {
        if (completed.prepared() != prepared.prepared()) throw new IllegalArgumentException("Result belongs to another preparation");
        var codec = new OptimizationConfigurationCodec();
        var config = codec.decode(completed.metadata().parametersJson());
        if (config.stability().isPresent() && !config.stability().get().equals(objective(prepared, config.stability().get().softBound())))
            throw new IllegalArgumentException("Stability metadata differs from the actual source reference");
        var evaluator = codec.evaluator(config, prepared.prepared().problem());
        Diagnostics result = diagnostics(prepared.prepared().problem(), prepared.reference(), prepared.prepared().initialSchedule(),
                completed.result().bestSchedule(), prepared.prepared().lockedRequestIds(), evaluator);
        if (!evaluator.evaluate(prepared.prepared().problem(), completed.result().bestSchedule()).equals(completed.result().bestFitness())) throw new IllegalArgumentException("Result fitness differs from the configured evaluator");
        return result;
    }
    public Diagnostics diagnostics(OptimizationProblem problem, Schedule reference, Schedule initialSchedule,
                                   Schedule candidate, Set<Long> locks, FitnessEvaluator evaluator) {
        FitnessEvaluator raw = evaluator instanceof IntegerStabilityEvaluator stable ? stable::rawFitness : evaluator;
        ScheduleService editor = new ScheduleService(monday, raw);
        SchedulingInputs.unchangedLocks(initialSchedule, candidate, locks);
        var before = editor.evaluate(problem, initialSchedule, locks);
        var after = editor.evaluate(problem, candidate, locks);
        return new Diagnostics(before.evaluated().fitness(), after.evaluated().fitness(), changedRequestIds(reference, candidate));
    }
    public Set<Long> changedRequestIds(Schedule previousSchedule, Schedule candidate) {
        return com.hospitalscheduler.optimization.common.ScheduleChanges.changedRequestIds(previousSchedule, candidate);
    }

    public long countChangedAssignments(Schedule previousSchedule, Schedule candidate) { return changedRequestIds(previousSchedule, candidate).size(); }
    public ScheduleSnapshot.StoredResult saveCandidate(DefaultOptimizationService optimization, PreparedRescheduling prepared,
                                                       OptimizationService.CompletedRun completed) {
        if (completed.prepared() != prepared.prepared() || completed.metadata().code().equals(prepared.source().snapshot().code()))
            throw new IllegalArgumentException("Save a distinct candidate from this preparation");
        diagnostics(prepared, completed);
        return optimization.save(completed);
    }
}
