package com.hospitalscheduler.optimization.branchandbound;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SixRequestReferenceTest {
    @Test
    void provesTheHandCalculatedOptimumAndAgreesWithAll720FeasiblePermutations() {
        var problem = SixRequestReference.problem();
        var evaluator = new DefaultFitnessEvaluator();
        var initial = SixRequestReference.initialSchedule(problem);
        assertEquals(new FitnessBreakdown(0, 38), evaluator.evaluate(problem, initial));
        assertEquals(22, enumerate(problem, new ArrayList<>(), evaluator));
        OptimizationResult result = run(problem, initial, 10000);
        assertEquals(OptimizationStatus.OPTIMAL, result.status());
        assertEquals(StoppingPolicy.StopReason.EXHAUSTIVE_SEARCH, result.stopReason());
        assertEquals(SixRequestReference.OPTIMUM, result.bestFitness());
        assertEquals(result.bestFitness(), evaluator.evaluate(problem, result.bestSchedule()));
        assertTrue(ScheduleCompletenessValidator.isComplete(problem, result.bestSchedule()));
    }

    @Test
    void aShortBudgetCannotCertifyTheReferenceOptimum() {
        var problem = SixRequestReference.problem();
        var initial = SixRequestReference.initialSchedule(problem);
        OptimizationResult result = run(problem, initial, 1);
        assertEquals(OptimizationStatus.FEASIBLE, result.status());
        assertEquals(StoppingPolicy.StopReason.ITERATION_LIMIT, result.stopReason());
    }

    private static OptimizationResult run(OptimizationProblem problem, Schedule initial, int iterations) {
        var request = new OptimizationRequest(problem, new OptimizationParameters(42, iterations),
                new DefaultFitnessEvaluator(), initial, Set.of(),
                new StoppingPolicy(iterations, Optional.empty(), OptionalInt.empty()), new RunControl());
        return new BranchAndBoundOptimizer(SixRequestReference.MONDAY).optimize(request, progress -> {});
    }

    // Every feasible schedule fills all six slots. Enumerate their permutations independently of B&B.
    private static double enumerate(OptimizationProblem problem, List<Appointment> appointments,
                                    DefaultFitnessEvaluator evaluator) {
        if (appointments.size() == 6) {
            return evaluator.evaluate(problem, new Schedule(appointments)).softCost();
        }
        double best = Double.POSITIVE_INFINITY;
        for (var request : problem.getRequests()) {
            if (appointments.stream().anyMatch(a -> a.getRequest().getId() == request.getId())) continue;
            var start = SixRequestReference.MONDAY.atTime(9, 0).plusMinutes(appointments.size() * 15L);
            appointments.add(new Appointment(request, problem.getDoctors().get(0), problem.getRooms().get(0),
                    new TimeSlot(start, start.plusMinutes(15))));
            best = Math.min(best, enumerate(problem, appointments, evaluator));
            appointments.remove(appointments.size() - 1);
        }
        return best;
    }
}
