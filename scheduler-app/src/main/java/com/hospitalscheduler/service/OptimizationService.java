package com.hospitalscheduler.service;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.repository.*;
import java.time.LocalDate;
import java.util.*;

/** Scheduling boundary; repository-backed preparation and saving are implemented in the service slice. */
public interface OptimizationService {
    record PreparedSchedule(HospitalWeek week, OptimizationProblem problem, Schedule initialSchedule,
                            Set<Long> lockedRequestIds) {
        public PreparedSchedule {
            Objects.requireNonNull(week); Objects.requireNonNull(problem); Objects.requireNonNull(initialSchedule);
            lockedRequestIds = Set.copyOf(lockedRequestIds);
            new Neighborhood(week.startsOn()).enumerate(problem, initialSchedule, lockedRequestIds, () -> false);
        }
    }

    /** engineConfigJson is the engine object; metadata.parametersJson is the complete persisted envelope. */
    record RunSettings(ScheduleSnapshot.RunMetadata metadata, String engineConfigJson,
                       OptimizationParameters parameters, StoppingPolicy stoppingPolicy, FitnessEvaluator evaluator) {
        public RunSettings {
            Objects.requireNonNull(metadata); Objects.requireNonNull(engineConfigJson); Objects.requireNonNull(parameters);
            Objects.requireNonNull(stoppingPolicy); Objects.requireNonNull(evaluator);
            if (parameters.seed() != metadata.randomSeed() || parameters.maxIterations() != stoppingPolicy.maxIterations())
                throw new IllegalArgumentException("Metadata, parameters and stopping policy must describe the same run");
        }
    }

    record CompletedRun(PreparedSchedule prepared, ScheduleSnapshot.RunMetadata metadata, OptimizationResult result) {
        public CompletedRun {
            Objects.requireNonNull(prepared); Objects.requireNonNull(metadata); Objects.requireNonNull(result);
            checkMetadata(prepared, metadata);
            new Neighborhood(prepared.week().startsOn()).enumerate(prepared.problem(), result.bestSchedule(), prepared.lockedRequestIds(), () -> false);
            Map<Long, Appointment> baseline = new HashMap<>();
            prepared.initialSchedule().getAppointments().forEach(a -> baseline.put(a.getRequest().getId(), a));
            for (Appointment a : result.bestSchedule().getAppointments()) {
                if (!prepared.lockedRequestIds().contains(a.getRequest().getId())) continue;
                Appointment old = baseline.get(a.getRequest().getId());
                if (a.getDoctor().getId() != old.getDoctor().getId() || a.getRoom().getId() != old.getRoom().getId()
                        || !a.getTimeSlot().getStart().equals(old.getTimeSlot().getStart())
                        || !a.getTimeSlot().getEnd().equals(old.getTimeSlot().getEnd())) throw new IllegalArgumentException("Result changes a locked assignment");
            }
        }
    }

    /** Binds one fresh optimizer to an immutable prepared snapshot and settings. */
    record ExecutionPlan(PreparedSchedule prepared, RunSettings settings, Optimizer optimizer) {
        public ExecutionPlan {
            Objects.requireNonNull(prepared); Objects.requireNonNull(settings); Objects.requireNonNull(optimizer);
            checkMetadata(prepared, settings.metadata());
        }
        public OptimizationRequest request(RunControl control) {
            return new OptimizationRequest(prepared.problem(), settings.parameters(), settings.evaluator(),
                    prepared.initialSchedule(), prepared.lockedRequestIds(), settings.stoppingPolicy(), control);
        }
        public CompletedRun completed(OptimizationResult result) { return new CompletedRun(prepared, settings.metadata(), result); }
    }

    PreparedSchedule prepare(String hospitalCode, LocalDate monday, Optional<String> initialScheduleCode,
                             Set<Long> additionalLockedRequestIds);
    ExecutionPlan plan(PreparedSchedule prepared, RunSettings settings);
    ScheduleSnapshot.StoredResult save(CompletedRun run);
    Optional<ScheduleSnapshot.StoredResult> load(String scheduleCode, OptimizationProblem problem);

    /** Same plan used by RunManager; no persistence is implicit in execution. */
    default CompletedRun execute(PreparedSchedule prepared, RunSettings settings, RunControl control, ProgressListener listener) {
        ExecutionPlan execution = plan(prepared, settings);
        return execution.completed(execution.optimizer().optimize(execution.request(control), listener));
    }

    private static void checkMetadata(PreparedSchedule prepared, ScheduleSnapshot.RunMetadata metadata) {
        if (!metadata.hospitalCode().equals(prepared.week().hospital().code()) || !metadata.startsOn().equals(prepared.week().startsOn()))
            throw new IllegalArgumentException("Run metadata belongs to another hospital or week");
    }
}
