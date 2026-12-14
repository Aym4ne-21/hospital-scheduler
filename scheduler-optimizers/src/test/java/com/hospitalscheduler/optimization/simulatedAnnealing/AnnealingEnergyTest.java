package com.hospitalscheduler.optimization.simulatedAnnealing;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class AnnealingEnergyTest {
    private OptimizationRequest request(OptimizationProblem problem, Schedule initial, FitnessEvaluator evaluator) {
        return new OptimizationRequest(problem, new OptimizationParameters(42, 2), evaluator, initial, Set.of(),
                new StoppingPolicy(2, Optional.empty(), OptionalInt.empty()), new RunControl());
    }
    @Test void lexicographicTransitionCorrectsTheFixedPenaltyCounterexampleWithoutABound() {
        var problem = SixRequestReference.problem();
        var evaluator = new DefaultFitnessEvaluator(10, 1, 1);
        double penalty = evaluator.computeHardPenaltyMultiplier(problem);
        var feasible = new FitnessBreakdown(0, 10001); var infeasible = new FitnessBreakdown(1, 0);
        assertTrue(penalty > feasible.softCost());
        assertTrue(SimulatedAnnealingOptimizer.delta(feasible, infeasible, penalty) > 0);
        assertTrue(SimulatedAnnealingOptimizer.delta(infeasible, feasible, penalty) < 0);
        assertEquals(10000, SimulatedAnnealingOptimizer.transitionDelta(feasible, infeasible, 10000));
        assertEquals(-10000, SimulatedAnnealingOptimizer.transitionDelta(infeasible, feasible, 10000));
        AtomicInteger bounds = new AtomicInteger();
        var observed = new DefaultFitnessEvaluator(10, 1, 1) {
            @Override public double computeHardPenaltyMultiplier(OptimizationProblem p) {
                bounds.incrementAndGet(); return super.computeHardPenaltyMultiplier(p);
            }
            @Override public FitnessBreakdown evaluate(OptimizationProblem p, Schedule s) { return feasible; }
        };
        var optimizer = new SimulatedAnnealingOptimizer(new GeometricCooling(100, 0.95, 0.01), true, true);
        optimizer.optimize(request(problem, SixRequestReference.initialSchedule(problem), observed), progress -> { });
        assertEquals(0, bounds.get());
    }
    @Test void exactDifferencesPreserveOrderingEvenWhenAbsoluteEnergyLosesPrecision() {
        var values = new ArrayList<FitnessBreakdown>();
        for (int hard : List.of(0, 1, Integer.MAX_VALUE))
            for (double soft : new double[]{0, Double.MIN_VALUE, 1, Math.nextUp(1.0), 9999, 10001, Double.MAX_VALUE})
                values.add(new FitnessBreakdown(hard, soft));
        for (var before : values) for (var after : values) {
            double delta = SimulatedAnnealingOptimizer.transitionDelta(before, after, 10000);
            assertTrue(Double.isFinite(delta));
            assertEquals(after.isBetterThan(before), delta < 0);
            assertEquals(before.isBetterThan(after), delta > 0);
            assertEquals(-delta, SimulatedAnnealingOptimizer.transitionDelta(after, before, 10000), 0);
        }
        assertThrows(IllegalArgumentException.class, () -> SimulatedAnnealingOptimizer.energy(new FitnessBreakdown(1, Double.MIN_VALUE), 10000));
        assertEquals(Double.MAX_VALUE, SimulatedAnnealingOptimizer.delta(new FitnessBreakdown(0, 0), new FitnessBreakdown(2, 0), Double.MAX_VALUE));
        assertTrue(Double.isFinite(SimulatedAnnealingOptimizer.calibrateInitialTemperature(List.of(Double.MAX_VALUE, Double.MAX_VALUE), 0.99, 100)));
    }
    @Test void validRunsContinueWhenRepeatedShiftsExceedTheSharedEstimate() {
        var original = SixRequestReference.problem(); var monday = SixRequestReference.MONDAY.atStartOfDay();
        var shift = new TimeSlot(monday, monday.plusWeeks(1));
        var doctor = new Doctor(1, "Doctor", "CARDIOLOGY", List.of(shift, shift, shift), List.of());
        var problem = new OptimizationProblem(List.of(doctor), original.getRooms(), original.getRequests());
        var appointments = new ArrayList<Appointment>();
        for (int i = 0; i < problem.getRequests().size(); i++) {
            var start = i == 0 ? monday : monday.plusDays(6);
            appointments.add(new Appointment(problem.getRequests().get(i), doctor, problem.getRooms().get(0), new TimeSlot(start, start.plusMinutes(15))));
        }
        var initial = new Schedule(appointments); var evaluator = new DefaultFitnessEvaluator(0, 10, 0);
        assertTrue(evaluator.evaluate(problem, initial).softCost() > evaluator.computeHardPenaltyMultiplier(problem));
        var result = new SimulatedAnnealingOptimizer().optimize(request(problem, initial, evaluator), p -> { });
        assertEquals(2, result.completedIterations());
        assertTrue(Double.isFinite(result.bestFitness().softCost()));
    }
    @Test void calibrationAndAcceptanceSupportArbitrarilyLargeFiniteSoftCosts() {
        var problem = SixRequestReference.problem();
        for (boolean calibration : List.of(false, true)) {
            AtomicInteger calls = new AtomicInteger();
            FitnessEvaluator evaluator = (p, s) -> new FitnessBreakdown(0, calls.incrementAndGet() == 1 ? 0 : Double.MAX_VALUE);
            var optimizer = new SimulatedAnnealingOptimizer(new GeometricCooling(100, 0.95, 0.01), calibration, false);
            var result = optimizer.optimize(request(problem, SixRequestReference.initialSchedule(problem), evaluator), p -> { });
            assertEquals(2, result.completedIterations());
            assertTrue(calls.get() >= 3);
            assertEquals(0, result.bestFitness().softCost());
        }
    }
    @Test void transitionScalePreservesSoftUnitsAndMeaningfulMetropolisCalibration() {
        double hardLoss = SimulatedAnnealingOptimizer.transitionDelta(new FitnessBreakdown(0, 10001), new FitnessBreakdown(1, 0), 10000);
        double temperature = SimulatedAnnealingOptimizer.calibrateInitialTemperature(List.of(hardLoss), 0.8, 100);
        assertEquals(0.8, SimulatedAnnealingOptimizer.acceptanceProbability(hardLoss, temperature), 1e-12);
        assertEquals(0, SimulatedAnnealingOptimizer.acceptanceProbability(hardLoss, 0.01));
        assertEquals(7, SimulatedAnnealingOptimizer.transitionDelta(new FitnessBreakdown(3, 10001), new FitnessBreakdown(3, 10008), 10000));
        assertEquals(10005, SimulatedAnnealingOptimizer.transitionDelta(new FitnessBreakdown(1, 2), new FitnessBreakdown(2, 7), 10000));
        assertEquals(Double.MIN_VALUE, SimulatedAnnealingOptimizer.transitionDelta(new FitnessBreakdown(0, Double.MAX_VALUE), new FitnessBreakdown(1, 0), Double.MIN_VALUE));
    }
}
