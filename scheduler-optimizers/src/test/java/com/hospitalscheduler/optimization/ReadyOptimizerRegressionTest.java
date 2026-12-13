package com.hospitalscheduler.optimization;

import com.hospitalscheduler.optimization.config.*;
import com.hospitalscheduler.optimization.simulatedAnnealing.*;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class ReadyOptimizerRegressionTest {
    @Test void annealingCalibrationHonorsZeroBudgetAndCountsEveryEvaluation() {
        var problem = SixRequestReference.problem();
        var evaluations = new AtomicInteger();
        FitnessEvaluator evaluator = (p,s) -> { evaluations.incrementAndGet(); return new DefaultFitnessEvaluator().evaluate(p,s); };
        var request = new OptimizationRequest(problem, new OptimizationParameters(42, 100), evaluator,
                SixRequestReference.initialSchedule(problem), Set.of(), new StoppingPolicy(100, Optional.of(Duration.ZERO), OptionalInt.empty()), new RunControl());
        var result = new SimulatedAnnealingOptimizer(new GeometricCooling(100,.95,.01),true,true).optimize(request,p->{});
        assertEquals(1, evaluations.get());
        assertEquals(evaluations.get(), result.evaluationCount());
        assertEquals(StoppingPolicy.StopReason.TIME_LIMIT, result.stopReason());
    }
    @Test void annealingHonorsInterruptionBeforeCalibration() {
        var problem = SixRequestReference.problem();
        var request = new OptimizationRequest(problem, new OptimizationParameters(42, 100), new DefaultFitnessEvaluator(),
                SixRequestReference.initialSchedule(problem), Set.of(), new StoppingPolicy(100, Optional.empty(), OptionalInt.empty()), new RunControl());
        Thread.currentThread().interrupt();
        try {
            var result = new SimulatedAnnealingOptimizer(new GeometricCooling(100,.95,.01),true,true).optimize(request,p->{});
            assertEquals(StoppingPolicy.StopReason.INTERRUPTED, result.stopReason());
            assertEquals(1, result.evaluationCount());
        } finally { Thread.interrupted(); }
    }
    @Test void normalizedStabilitySupportsEveryEngineAndFullFractionalWeights() {
        var problem = SixRequestReference.problem();
        var initial = SixRequestReference.initialSchedule(problem);
        var reference = initial.getAppointments().stream().map(a -> new StabilityObjective.Reference(a.getRequest().getId(),
                a.getDoctor().getId(),a.getRoom().getId(),a.getTimeSlot().getStart())).toList();
        var objective = new StabilityObjective(1,"source",SixRequestReference.MONDAY,0,reference,"stability-normalized.v1");
        var codec = new OptimizationConfigurationCodec();
        for (var algorithm : OptimizerRegistry.implemented().algorithms()) {
            var config = new OptimizationConfiguration(algorithm.code(),42,3,Optional.empty(),OptionalInt.empty(),
                    new OptimizationConfiguration.Weights(.5,1.5,2.5),"saved-schedule.v1","{}",Optional.of(objective));
            assertEquals(config,codec.decode(codec.encode(config)));
            var evaluator = codec.evaluator(config,problem);
            var moved = new MoveDescriptor.SwapAppointments(1,6).applyTo(initial,problem,Set.of());
            assertTrue(evaluator.evaluate(problem,initial).isBetterThan(evaluator.evaluate(problem,moved)));
            var request = new OptimizationRequest(problem,config.parameters(),evaluator,initial,Set.of(1L),config.stoppingPolicy(),new RunControl());
            var result = OptimizerRegistry.implemented().create(algorithm.code(),SixRequestReference.MONDAY,config.engineConfigJson()).optimize(request,p->{});
            assertEquals(CanonicalScheduleSerializer.serialize(initial),CanonicalScheduleSerializer.serialize(result.bestSchedule()),algorithm.code());
        }
    }
}
