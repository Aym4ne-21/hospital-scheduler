package com.hospitalscheduler.service;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import com.hospitalscheduler.repository.*;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import static org.junit.jupiter.api.Assertions.*;

class OptimizationServiceContractTest {
    private final LocalDate monday = LocalDate.of(2026, 11, 16);
    private OptimizationService.PreparedSchedule prepared() {
        HospitalWeek week = DemoInstanceFactory.createDemoWeek(monday);
        OptimizationProblem problem = HospitalWeekMapper.toOptimizationProblem(week);
        Schedule seed = new GreedyScheduleConstructor(monday).createSeed(problem, List.of());
        return new OptimizationService.PreparedSchedule(week, problem, seed, Set.of(problem.getRequests().get(0).getId()));
    }
    private OptimizationService.RunSettings settings(OptimizationService.PreparedSchedule prepared, long metadataSeed) {
        var metadata = new ScheduleSnapshot.RunMetadata("contract-run", prepared.week().hospital().code(), monday,
                OptimizerRegistry.implemented().algorithm("greedy.v1"), "{}", metadataSeed);
        return new OptimizationService.RunSettings(metadata, "{}", new OptimizationParameters(42, 0),
                new StoppingPolicy(0, Optional.empty(), OptionalInt.empty()), new DefaultFitnessEvaluator());
    }
    @Test void planUsesTheWorkersControlAndPreservesExactResultAndLocks() {
        var prepared = prepared(); var settings = settings(prepared, 42);
        var plan = new OptimizationService.ExecutionPlan(prepared, settings,
                OptimizerRegistry.implemented().create("greedy.v1", monday, settings.engineConfigJson()));
        RunControl control = new RunControl();
        OptimizationRequest request = plan.request(control);
        assertSame(control, request.runControl()); assertEquals(prepared.lockedRequestIds(), request.lockedRequestIds());
        OptimizationResult result = plan.optimizer().optimize(request, p -> { });
        assertSame(result, plan.completed(result).result());
        assertSame(prepared.initialSchedule(), result.bestSchedule());
        assertEquals(1, result.evaluationCount());
    }
    @Test void rejectsMetadataAndPreparationMismatch() {
        var prepared = prepared();
        assertThrows(IllegalArgumentException.class, () -> settings(prepared, 7));
        assertThrows(IllegalArgumentException.class, () -> new OptimizationService.PreparedSchedule(prepared.week(), prepared.problem(),
                prepared.initialSchedule(), Set.of(Long.MAX_VALUE)));
        var wrong = new ScheduleSnapshot.RunMetadata("run", "another-hospital", monday,
                OptimizerRegistry.implemented().algorithm("greedy.v1"), "{}", 42);
        var settings = new OptimizationService.RunSettings(wrong, "{}", new OptimizationParameters(42, 0),
                new StoppingPolicy(0, Optional.empty(), OptionalInt.empty()), new DefaultFitnessEvaluator());
        assertThrows(IllegalArgumentException.class, () -> new OptimizationService.ExecutionPlan(prepared, settings,
                OptimizerRegistry.implemented().create("greedy.v1", monday, "{}")));
    }
    @Test void completedRunRejectsAChangedLockedAppointment() {
        var prepared = prepared(); long id = prepared.lockedRequestIds().iterator().next();
        var original = prepared.initialSchedule().getAppointments().stream().filter(a -> a.getRequest().getId() == id).findFirst().orElseThrow();
        Schedule moved = new MoveDescriptor.MoveAppointment(id, original.getTimeSlot().getStart().plusMinutes(15))
                .applyTo(prepared.initialSchedule(), prepared.problem(), Set.of());
        FitnessBreakdown fitness = new DefaultFitnessEvaluator().evaluate(prepared.problem(), moved);
        OptimizationResult result = new OptimizationResult(moved, fitness, List.of(fitness), OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND,
                StoppingPolicy.StopReason.COMPLETED, 0, 1, java.time.Duration.ZERO, java.time.Duration.ZERO);
        assertThrows(IllegalArgumentException.class, () -> new OptimizationService.CompletedRun(prepared, settings(prepared, 42).metadata(), result));
    }
    @Test void runManagerContractComposesWithoutAnAlternativeRequestOrResult() {
        var prepared = prepared(); var settings = settings(prepared, 42);
        var plan = new OptimizationService.ExecutionPlan(prepared, settings,
                OptimizerRegistry.implemented().create("greedy.v1", monday, "{}"));
        List<RunEvent> events = new ArrayList<>();
        RunManager manager = new InlineManager();
        RunHandle handle = manager.submit(plan.optimizer(), plan::request, events::add);
        var completed = handle.result().thenApply(plan::completed).toCompletableFuture().join();
        assertFalse(events.isEmpty()); assertEquals(handle.id(), events.get(0).runId());
        assertSame(prepared.initialSchedule(), completed.result().bestSchedule());
        manager.close();
    }
    /** Test double exercises the seam; it is deliberately not a production executor. */
    private static class InlineManager implements RunManager {
        @Override public RunHandle submit(Optimizer optimizer, Function<RunControl, OptimizationRequest> factory, Consumer<RunEvent> listener) {
            UUID id = UUID.randomUUID(); RunControl control = new RunControl();
            CompletableFuture<OptimizationResult> result = new CompletableFuture<>();
            try { result.complete(optimizer.optimize(factory.apply(control), p -> listener.accept(new RunEvent(id, p)))); }
            catch (RuntimeException exception) { result.completeExceptionally(exception); }
            return new RunHandle() {
                @Override public UUID id() { return id; }
                @Override public CompletionStage<OptimizationResult> result() { return result.minimalCompletionStage(); }
                @Override public void pause() { control.pause(); }
                @Override public void resume() { control.resume(); }
                @Override public void cancel() { control.cancel(); }
            };
        }
        @Override public void close() { }
    }
}
