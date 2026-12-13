package com.hospitalscheduler.optimization.genetic;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.common.*;
import com.hospitalscheduler.optimization.config.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static com.hospitalscheduler.optimization.genetic.GeneticTestInputs.*;
import static org.junit.jupiter.api.Assertions.*;

class IntegerStabilityEvaluatorTest {
    private StabilityObjective objective(OptimizationProblem p, Schedule reference, OptimizationConfiguration.Weights weights) {
        return new StabilityObjective(99, "source", MONDAY, IntegerStabilityEvaluator.softBound(p, MONDAY, weights),
                reference.getAppointments().stream().map(a -> new StabilityObjective.Reference(a.getRequest().getId(), a.getDoctor().getId(),
                        a.getRoom().getId(), a.getTimeSlot().getStart())).toList());
    }
    @Test void exactEncodingPrioritizesChangesBeforeSoftCostAndPreservesHardDiagnostics() {
        var p = problem(); var reference = schedule(p, 540, 570); var weights = new OptimizationConfiguration.Weights(1, 1, 0);
        var objective = objective(p, reference, weights); var evaluator = new IntegerStabilityEvaluator(p, weights, objective);
        var earlier = schedule(p, 480, 570); var later = schedule(p, 510, 570);
        assertTrue(evaluator.rawFitness(p, earlier).isBetterThan(evaluator.rawFitness(p, reference)));
        assertTrue(evaluator.evaluate(p, reference).isBetterThan(evaluator.evaluate(p, earlier)));
        assertTrue(evaluator.evaluate(p, earlier).isBetterThan(evaluator.evaluate(p, later)));
        assertEquals(objective.softBound() + 1 + evaluator.rawFitness(p, earlier).softCost(), evaluator.evaluate(p, earlier).softCost());
        var bad = schedule(p, 540, 540); var repair = schedule(p, 480, 510);
        var badEvaluator = new IntegerStabilityEvaluator(p, weights, objective(p, bad, weights));
        assertTrue(badEvaluator.evaluate(p, repair).isBetterThan(badEvaluator.evaluate(p, bad)));
        assertEquals(badEvaluator.rawFitness(p, bad).violationDetails(), badEvaluator.evaluate(p, bad).violationDetails());
        assertEquals(badEvaluator.rawFitness(p, bad).hardViolations(), badEvaluator.evaluate(p, bad).hardViolations());
    }
    @Test void boundsCoverInfeasibleWeeklyCandidatesAndDuplicateWorkingShifts() {
        var original = problem(); var d = original.getDoctors().get(0);
        var duplicate = new Doctor(d.getId(), d.getName(), d.getSpecialty(), List.of(d.getWorkingHours().get(0), d.getWorkingHours().get(0)), List.of());
        var p = new OptimizationProblem(List.of(duplicate), original.getRooms(), original.getRequests());
        var weights = new OptimizationConfiguration.Weights(2, 3, 0);
        var reference = schedule(p, 540, 570); var objective = objective(p, reference, weights);
        assertEquals(672L * (2 * 3 + 3 * 2), objective.softBound());
        var evaluator = new IntegerStabilityEvaluator(p, weights, objective);
        for (int a : List.of(0, 480, 495, 540, 570, 690, 10050)) for (int b : List.of(0, 480, 495, 540, 570, 690, 10050)) {
            var candidate = schedule(p, a, b); var raw = evaluator.rawFitness(p, candidate); var encoded = evaluator.evaluate(p, candidate);
            assertEquals(Math.rint(raw.softCost()), raw.softCost()); assertTrue(raw.softCost() <= objective.softBound());
            assertEquals((objective.softBound() + 1) * ScheduleChanges.changedRequestIds(reference, candidate).size() + raw.softCost(), encoded.softCost());
        }
    }
    @Test void rejectsUnsupportedWeightsBoundsAndWrongProblemBeforeEvaluation() {
        var p = problem(); var reference = schedule(p, 540, 570);
        for (var weights : List.of(new OptimizationConfiguration.Weights(0.5, 1, 0), new OptimizationConfiguration.Weights(1, 0.25, 0),
                new OptimizationConfiguration.Weights(1, 1, 1), new OptimizationConfiguration.Weights(1L << 52, 1, 0)))
            assertThrows(IllegalArgumentException.class, () -> IntegerStabilityEvaluator.softBound(p, MONDAY, weights));
        var weights = new OptimizationConfiguration.Weights(1, 1, 0); var objective = objective(p, reference, weights);
        assertThrows(IllegalArgumentException.class, () -> new IntegerStabilityEvaluator(p, weights,
                new StabilityObjective(99, "source", MONDAY, objective.softBound() + 1, objective.reference())));
        var evaluator = new IntegerStabilityEvaluator(p, weights, objective);
        assertThrows(IllegalArgumentException.class, () -> evaluator.evaluate(problem(), reference));
    }
    @Test void exactDoubleCapacityBoundaryAndZeroWeightsAreExplicit() {
        var p = problem(); var reference = schedule(p, 540, 570);
        var refs = objective(p, reference, new OptimizationConfiguration.Weights(0, 0, 0)).reference();
        long largest = (StabilityObjective.MAX_EXACT - 2) / 3;
        assertDoesNotThrow(() -> new StabilityObjective(99, "source", MONDAY, largest, refs));
        assertThrows(IllegalArgumentException.class, () -> new StabilityObjective(99, "source", MONDAY, largest + 1, refs));
        var zero = new IntegerStabilityEvaluator(p, new OptimizationConfiguration.Weights(0, 0, 0), objective(p, reference, new OptimizationConfiguration.Weights(0, 0, 0)));
        assertEquals(1, zero.evaluate(p, schedule(p, 480, 570)).softCost());
    }
    @Test void codecRoundTripsReferenceEscapesAndRejectsTamperingWithoutChangingBaseJson() {
        var p = problem(); var weights = new OptimizationConfiguration.Weights(1, 1, 0);
        var objective = objective(p, schedule(p, 540, 570), weights);
        objective = new StabilityObjective(99, "source\"\\\n", MONDAY, objective.softBound(), objective.reference());
        var config = new OptimizationConfiguration("ga.v1", 42, 2, Optional.empty(), OptionalInt.empty(), weights,
                "saved-schedule.v1", "{}", Optional.of(objective));
        var codec = new OptimizationConfigurationCodec(); var json = codec.encode(config);
        assertThrows(IllegalArgumentException.class, () -> codec.decode(json.replace("\"waiting\":1", "\"waiting\":1.00000000000000000001")));
        assertEquals(config, codec.decode(json)); assertEquals(json, codec.encode(codec.decode(json)));
        assertInstanceOf(IntegerStabilityEvaluator.class, codec.evaluator(config, p));
        assertThrows(IllegalArgumentException.class, () -> codec.evaluator(config));
        assertThrows(IllegalArgumentException.class, () -> codec.decode(json.replace("stability-integer.v1", "stability-integer.v2")));
        assertThrows(IllegalArgumentException.class, () -> codec.decode(json.replace("\"softBound\":", "\"unknown\":")));
        var legacy = new OptimizationConfiguration("greedy.v1", 1, 0, Optional.empty(), OptionalInt.empty(), weights, "structural-seed.v1");
        assertFalse(codec.encode(legacy).contains("objective")); assertEquals(legacy, codec.decode(codec.encode(legacy)));
        var huge = new StabilityObjective(99, "x".repeat(65536), MONDAY, objective.softBound(), objective.reference());
        var tooLarge = new OptimizationConfiguration("ga.v1", 42, 2, Optional.empty(), OptionalInt.empty(), weights, "saved-schedule.v1", "{}", Optional.of(huge));
        assertThrows(IllegalArgumentException.class, () -> codec.encode(tooLarge));
    }
    @Test void rejectsUnclippedWindowsAndAlteredCanonicalCandidateData() {
        var p = problem(); var q = p.getRequests().get(0);
        var outside = new AppointmentRequest(q.getId(), q.getPatient(), q.getSpecialty(), q.getDurationMinutes(), q.getUrgency(),
                List.of(new TimeSlot(MONDAY.minusDays(1).atStartOfDay(), MONDAY.atTime(12, 0))), q.getRequiredEquipment());
        var invalid = new OptimizationProblem(p.getDoctors(), p.getRooms(), List.of(outside, p.getRequests().get(1)));
        var weights = new OptimizationConfiguration.Weights(1, 1, 0);
        assertThrows(IllegalArgumentException.class, () -> IntegerStabilityEvaluator.softBound(invalid, MONDAY, weights));
        var reference = schedule(p, 540, 570); var evaluator = new IntegerStabilityEvaluator(p, weights, objective(p, reference, weights));
        var a = reference.getAppointments().get(0);
        var changed = new AppointmentRequest(q.getId(), q.getPatient(), q.getSpecialty(), q.getDurationMinutes(), 0, q.getAvailableSlots(), q.getRequiredEquipment());
        var spoofed = new Schedule(List.of(new Appointment(changed, a.getDoctor(), a.getRoom(), a.getTimeSlot()), reference.getAppointments().get(1)));
        assertThrows(IllegalArgumentException.class, () -> evaluator.evaluate(p, spoofed));
    }
}
