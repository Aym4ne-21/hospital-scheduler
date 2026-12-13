package com.hospitalscheduler.service;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.common.IntegerStabilityEvaluator;
import com.hospitalscheduler.optimization.config.*;
import com.hospitalscheduler.repository.ScheduleSnapshot;
import org.junit.jupiter.api.Test;
import java.util.*;
import static com.hospitalscheduler.service.ServiceFixtures.*;
import static com.hospitalscheduler.service.ReschedulingFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class StabilityReschedulingTest {
    @Test void newlyRegisteredEnginesCannotOptIntoUnverifiedStabilityMode() {
        var f = new Fixture(updated(false, false), Set.of());
        var prepared = service.prepare(f.optimization, f.source, Set.of());
        for (String algorithm : List.of("hc.v1", "tabu.v1", "sa.v1"))
            assertThrows(IllegalArgumentException.class, () -> service.planStability(f.optimization, prepared, "new", settings(algorithm)));
    }
    private final ReschedulingService service = new ReschedulingService(MONDAY);
    private OptimizationConfiguration settings(String algorithm) {
        return new OptimizationConfiguration(algorithm, 42, 20, Optional.empty(), OptionalInt.empty(),
                new OptimizationConfiguration.Weights(1, 1, 0), "saved-schedule.v1");
    }
    @Test void stabilityRetainsFeasibleCurrentTimetableDespiteLowerBaseCostAlternatives() {
        var f = new Fixture(updated(false, false), Set.of()); var prepared = service.prepare(f.optimization, f.source, Set.of());
        var stable = service.planStability(f.optimization, prepared, "stable", settings("greedy.v1"));
        var base = service.planBaseFitness(f.optimization, prepared, "base", settings("greedy.v1"));
        var stableRun = stable.completed(stable.optimizer().optimize(stable.request(new RunControl()), p -> { }));
        var baseRun = base.completed(base.optimizer().optimize(base.request(new RunControl()), p -> { }));
        var stableDiagnostics = service.diagnostics(prepared, stableRun); var baseDiagnostics = service.diagnostics(prepared, baseRun);
        assertEquals(0, stableDiagnostics.changedCount()); assertTrue(baseDiagnostics.changedCount() > 0);
        assertTrue(baseDiagnostics.after().softCost() < stableDiagnostics.after().softCost());
        assertTrue(stableDiagnostics.compareStability(baseDiagnostics) < 0);
        assertEquals(CanonicalScheduleSerializer.serialize(f.original), CanonicalScheduleSerializer.serialize(stableRun.result().bestSchedule()));
    }
    @Test void absenceResultPersistsAndReloadsExactObjectiveAndSeparateRawDiagnostics() {
        var f = new Fixture(updated(true, false), Set.of()); var prepared = service.prepare(f.optimization, f.source, Set.of());
        var plan = service.planStability(f.optimization, prepared, "stable-absence", settings("greedy.v1"));
        var completed = plan.completed(plan.optimizer().optimize(plan.request(new RunControl()), p -> { }));
        var diagnostics = service.diagnostics(prepared, completed);
        assertEquals(0, diagnostics.after().hardViolations()); assertEquals(2, diagnostics.changedCount());
        var codec = new OptimizationConfigurationCodec(); var config = codec.decode(completed.metadata().parametersJson());
        var objective = config.stability().orElseThrow();
        assertEquals(99, objective.sourceVersionId()); assertEquals(f.source.snapshot().code(), objective.sourceCode());
        assertEquals((objective.softBound() + 1) * diagnostics.changedCount() + diagnostics.after().softCost(), completed.result().bestFitness().softCost());
        assertEquals(new DefaultFitnessEvaluator(1, 1, 0).evaluate(prepared.prepared().problem(), completed.result().bestSchedule()), diagnostics.after());
        var saved = service.saveCandidate(f.optimization, prepared, completed);
        var loaded = f.optimization.load("stable-absence", prepared.prepared().problem()).orElseThrow();
        assertEquals(ScheduleSnapshot.Status.CANDIDATE, saved.stored().status());
        assertSame(f.source, f.schedules.load(f.source.snapshot().code()).orElseThrow());
        assertEquals(config, codec.decode(loaded.stored().snapshot().parametersJson()));
        assertEquals(completed.result().bestFitness(), codec.evaluator(config, prepared.prepared().problem()).evaluate(prepared.prepared().problem(), loaded.schedule()));
        assertEquals(completed.result().history(), loaded.result().history());
        assertEquals(completed.result().evaluationCount(), loaded.result().evaluationCount());
        assertEquals(completed.result().completedIterations(), loaded.result().completedIterations());
        assertEquals(completed.result().stopReason(), loaded.result().stopReason());
        assertEquals(completed.result().status(), loaded.result().status());
        assertEquals(completed.result().activeElapsed(), loaded.result().activeElapsed());
        assertEquals(completed.result().wallElapsed(), loaded.result().wallElapsed());
    }
    @Test void verifiedEnginesRespectStabilityLocksAndUrgentRequestExclusion() {
        for (String algorithm : List.of("greedy.v1", "ga.v1", "bb.v1")) {
            var f = new Fixture(updated(false, true), Set.of(1L)); var prepared = service.prepare(f.optimization, f.source, Set.of());
            var plan = service.planStability(f.optimization, prepared, algorithm, settings(algorithm));
            assertInstanceOf(IntegerStabilityEvaluator.class, plan.settings().evaluator());
            var completed = plan.completed(plan.optimizer().optimize(plan.request(new RunControl()), p -> { }));
            assertTrue(ScheduleCompletenessValidator.isComplete(prepared.prepared().problem(), completed.result().bestSchedule()));
            var diagnostics = service.diagnostics(prepared, completed);
            assertEquals(0, diagnostics.after().hardViolations()); assertFalse(diagnostics.changedRequestIds().contains(3L));
            assertEquals(0, diagnostics.changedCount()); assertEquals(Set.of(1L), completed.prepared().lockedRequestIds());
            var moveNew = new MoveDescriptor.MoveAppointment(3, MONDAY.atTime(10, 30)).applyTo(prepared.prepared().initialSchedule(), prepared.prepared().problem(), Set.of(1L));
            var evaluator = (IntegerStabilityEvaluator) plan.settings().evaluator();
            assertEquals(evaluator.rawFitness(prepared.prepared().problem(), moveNew), evaluator.evaluate(prepared.prepared().problem(), moveNew));
        }
    }
    @Test void rejectsUnsupportedWeightsMissingContextAndChangedDataWithoutWriting() {
        var f = new Fixture(updated(false, false), Set.of()); var prepared = service.prepare(f.optimization, f.source, Set.of());
        assertThrows(IllegalArgumentException.class, () -> service.planStability(f.optimization, prepared, "bad", config("greedy.v1", 1)));
        var plan = service.planStability(f.optimization, prepared, "good", settings("greedy.v1"));
        var codec = new OptimizationConfigurationCodec(); var stable = codec.decode(plan.settings().metadata().parametersJson());
        assertThrows(IllegalArgumentException.class, () -> service.planBaseFitness(f.optimization, prepared, "bad-base", stable));
        assertThrows(IllegalArgumentException.class, () -> new OptimizationConfiguration("tabu.v1", 42, 1, Optional.empty(), OptionalInt.empty(),
                stable.weights(), "saved-schedule.v1", "{}", stable.stability()));
        var completed = plan.completed(plan.optimizer().optimize(plan.request(new RunControl()), p -> { }));
        service.saveCandidate(f.optimization, prepared, completed);
        var p = prepared.prepared().problem(); var q = p.getRequests().get(0);
        var changed = new AppointmentRequest(q.getId(), q.getPatient(), q.getSpecialty(), q.getDurationMinutes(), q.getUrgency() + 1, q.getAvailableSlots(), q.getRequiredEquipment());
        var changedProblem = new OptimizationProblem(p.getDoctors(), p.getRooms(), List.of(changed, p.getRequests().get(1)));
        assertThrows(IllegalArgumentException.class, () -> f.optimization.load("good", changedProblem));
        assertEquals(1, f.saves.get());
    }
}
