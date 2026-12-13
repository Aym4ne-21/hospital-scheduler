package com.hospitalscheduler.optimization;

import com.hospitalscheduler.optimization.config.*;
import com.hospitalscheduler.optimization.simulatedAnnealing.*;
import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AnnealingConfigurationTest {
    private final OptimizationConfigurationCodec codec = new OptimizationConfigurationCodec();

    private OptimizationConfiguration configuration(String engine) {
        return new OptimizationConfiguration("sa.v1", 42, 3, Optional.empty(), OptionalInt.empty(),
                new OptimizationConfiguration.Weights(1, 1, 1), "structural-seed.v1", engine);
    }
    @Test void defaultsMatchExistingConstructorAndSerializeAllEffectiveSettings() {
        var defaults = new SimulatedAnnealingOptimizer();
        var config = configuration("{}");
        var actual = (SimulatedAnnealingOptimizer) OptimizerRegistry.implemented().create("sa.v1", LocalDate.of(2026, 11, 16), config.engineConfigJson());
        assertEquals(defaults.getCoolingSchedule().getName(), actual.getCoolingSchedule().getName());
        assertEquals(defaults.getCoolingSchedule().initialTemperature(), actual.getCoolingSchedule().initialTemperature());
        assertEquals(defaults.getCoolingSchedule().minTemperature(), actual.getCoolingSchedule().minTemperature());
        assertEquals(((GeometricCooling) defaults.getCoolingSchedule()).alpha(), ((GeometricCooling) actual.getCoolingSchedule()).alpha());
        assertFalse(actual.isAutoCalibrateT0()); assertFalse(actual.isReheatingEnabled());
        assertEquals("{\"cooling\":\"GEOMETRIC\",\"initialTemperature\":100,\"minTemperature\":0.01,\"alpha\":0.95,"
                + "\"hardPenaltyWeight\":10000,\"autoCalibrateT0\":false,\"targetInitialAcceptance\":0.8,\"calibrationSamples\":20,"
                + "\"reheatingEnabled\":false,\"reheatStagnationThreshold\":50,\"reheatFactor\":2,\"maxReheats\":3}", config.engineConfigJson());
        assertEquals(config, codec.decode(codec.encode(config)));
    }
    @Test void bothCoolingStrategiesAndAllConstructorOptionsRoundTrip() {
        for (String cooling : List.of("\"GEOMETRIC\",\"alpha\":0.9", "\"LINEAR\",\"step\":2")) {
            var config = configuration("{\"cooling\":" + cooling + ",\"initialTemperature\":50,\"minTemperature\":0.5,"
                    + "\"hardPenaltyWeight\":20000,\"autoCalibrateT0\":true,\"targetInitialAcceptance\":0.7,\"calibrationSamples\":4,"
                    + "\"reheatingEnabled\":true,\"reheatStagnationThreshold\":2,\"reheatFactor\":3,\"maxReheats\":1}");
            assertEquals(config, codec.decode(codec.encode(config)));
            var actual = OptimizationConfigurationCodec.annealingConfig(config.engineConfigJson()).create();
            assertTrue(actual.isAutoCalibrateT0()); assertTrue(actual.isReheatingEnabled());
            assertEquals(50, actual.getCoolingSchedule().initialTemperature());
            assertEquals(0.5, actual.getCoolingSchedule().minTemperature());
            assertEquals(cooling.startsWith("\"LINEAR") ? 48 : 45, actual.getCoolingSchedule().temperatureAt(1));
        }
    }
    @Test void invalidAndIrrelevantOptionsAreRejectedBeforeEngineExecution() {
        for (String json : List.of("{\"cooling\":\"EXPONENTIAL\"}", "{\"step\":1}", "{\"cooling\":\"LINEAR\",\"alpha\":0.9}",
                "{\"initialTemperature\":0}", "{\"minTemperature\":101}", "{\"alpha\":1}", "{\"cooling\":\"LINEAR\",\"step\":0}",
                "{\"hardPenaltyWeight\":0}", "{\"autoCalibrateT0\":1}", "{\"reheatingEnabled\":\"TRUE\"}",
                "{\"targetInitialAcceptance\":1}", "{\"calibrationSamples\":-1}", "{\"reheatStagnationThreshold\":0}",
                "{\"reheatFactor\":1}", "{\"maxReheats\":-1}", "{\"calibrationSamples\":1.5}", "{\"unknown\":1}",
                "{\"initialTemperature\":1e999}", "{\"initialTemperature\":1e-999}", "{\"alpha\":0.9,\"alpha\":0.8}")) {
            assertThrows(IllegalArgumentException.class, () -> configuration(json), json);
            assertThrows(IllegalArgumentException.class, () -> OptimizerRegistry.implemented().create("sa.v1", LocalDate.of(2026, 11, 16), json), json);
        }
    }
    @Test void fixedPenaltyDoesNotGuaranteeTheSharedHardFirstOrdering() {
        var feasible = new FitnessBreakdown(0, 10001);
        var infeasible = new FitnessBreakdown(1, 0);
        assertTrue(feasible.isBetterThan(infeasible));
        assertTrue(infeasible.hardViolations() * SimulatedAnnealingOptimizer.DEFAULT_HARD_PENALTY + infeasible.softCost() < feasible.softCost());
        assertThrows(IllegalArgumentException.class, () -> SimulatedAnnealingOptimizer.delta(feasible, infeasible, SimulatedAnnealingOptimizer.DEFAULT_HARD_PENALTY));
    }
}
