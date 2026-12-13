package com.hospitalscheduler.optimization;

import com.hospitalscheduler.optimization.config.*;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class OptimizationConfigurationCodecTest {
    @Test void localSearchDefaultsAndRegistryTypesMatchExistingEngines() {
        assertEquals("{\"strategy\":\"STEEPEST_DESCENT\",\"maxRestarts\":0,\"restartSteps\":4}", codec.engineConfig("hc.v1", "{}"));
        assertEquals("{\"tenure\":15,\"aspiration\":true,\"diversification\":true,\"diversificationAfter\":20}", codec.engineConfig("tabu.v1", "{}"));
        var registry = OptimizerRegistry.implemented();
        var monday = java.time.LocalDate.of(2026, 11, 16);
        assertInstanceOf(com.hospitalscheduler.optimization.hillClimbing.HillClimbingOptimizer.class, registry.create("hc.v1", monday, "{}"));
        assertInstanceOf(com.hospitalscheduler.optimization.tabu.TabuSearchOptimizer.class, registry.create("tabu.v1", monday, "{}"));
    }
    @Test void localSearchOptionsRoundTripIncludingBooleanSettings() {
        for (var entry : Map.of("hc.v1", "{\"strategy\":\"FIRST_IMPROVEMENT\",\"maxRestarts\":2,\"restartSteps\":3}",
                "tabu.v1", "{\"tenure\":7,\"aspiration\":false,\"diversification\":false,\"diversificationAfter\":9}").entrySet()) {
            var config = new OptimizationConfiguration(entry.getKey(), 42, 3, Optional.empty(), OptionalInt.empty(),
                    new OptimizationConfiguration.Weights(1, 1, 1), "structural-seed.v1", entry.getValue());
            assertEquals(entry.getValue(), config.engineConfigJson());
            assertEquals(config, codec.decode(codec.encode(config)));
        }
    }
    @Test void localSearchInvalidSettingsAreRejectedByCodecAndRegistry() {
        var invalid = Map.of("hc.v1", List.of("{\"strategy\":\"RANDOM\"}", "{\"maxRestarts\":-1}",
                "{\"restartSteps\":0}", "{\"maxRestarts\":1.5}", "{\"maxRestarts\":true}", "{\"unknown\":1}", "{\"maxRestarts\":0,\"maxRestarts\":1}"),
                "tabu.v1", List.of("{\"tenure\":0}", "{\"diversificationAfter\":0}", "{\"aspiration\":1}",
                "{\"tenure\":true}", "{\"tenure\":2147483648}", "{\"unknown\":1}", "{\"tenure\":1,\"tenure\":2}"));
        var registry = OptimizerRegistry.implemented();
        invalid.forEach((algorithm, settings) -> settings.forEach(json -> {
            assertThrows(IllegalArgumentException.class, () -> codec.engineConfig(algorithm, json));
            assertThrows(IllegalArgumentException.class, () -> registry.create(algorithm, java.time.LocalDate.of(2026, 11, 16), json));
        }));
    }
    private final OptimizationConfigurationCodec codec = new OptimizationConfigurationCodec();
    private OptimizationConfiguration configuration() {
        return new OptimizationConfiguration("greedy.v1", Long.MIN_VALUE, 100,
                Optional.of(Duration.ofNanos(123456789)), OptionalInt.of(7),
                new OptimizationConfiguration.Weights(1.25, 0, 2), "structural-seed.v1");
    }
    @Test void roundTripsAllSettingsAndCanonicalizesJson() {
        var config = configuration(); String json = codec.encode(config);
        assertEquals(config, codec.decode(" \n" + json + "\t"));
        assertEquals(json, codec.encode(codec.decode(json.replace("1.25", "1.250e0"))));
        assertEquals(Long.MIN_VALUE, codec.decode(json).seed());
        assertEquals(config.parameters().maxIterations(), config.stoppingPolicy().maxIterations());
    }
    @Test void rejectsUnknownDuplicateAndUnsupportedFields() {
        String json = codec.encode(configuration());
        for (String invalid : List.of(json.replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
                json.replace("\"greedy.v1\"", "\"memetic.v1\""), json.replace("\"engine\":{}", "\"engine\":{\"unused\":1}"),
                json.replaceFirst("\\{", "{\"unknown\":1,"), json.replaceFirst("\\{", "{\"seed\":1,"),
                json.replace("\"maxIterations\":100", "\"maxIterations\":1.5"), json.replace("1.25", "-1"),
                json.replace("1.25", "1e999"), json.replace("1.25", "1e-999"), json + " trailing", json.replace("123456789", "9223372036854775808"))) {
            assertThrows(IllegalArgumentException.class, () -> codec.decode(invalid), invalid);
        }
    }
    @Test void rejectsMalformedJsonAndMissingFields() {
        for (String json : List.of("{}", "[]", "{", "null", "{\"seed\":01}", "{\"x\":\"\\q\"}", "{\"x\":1,}"))
            assertThrows(IllegalArgumentException.class, () -> codec.decode(json));
        assertThrows(IllegalArgumentException.class, () -> codec.decode(codec.encode(configuration()).replace("structural-seed.v1", "witness")));
    }
    @Test void absentLimitsAndEvaluatorProvenanceAreExplicit() {
        var config = new OptimizationConfiguration("bb.v1", 42, 0, Optional.empty(), OptionalInt.empty(),
                new OptimizationConfiguration.Weights(0, 0, 0), "saved-schedule.v1");
        assertEquals(config, codec.decode(codec.encode(config)));
        FitnessEvaluator evaluator = codec.evaluator(config);
        assertTrue(codec.matchesEvaluator(config, evaluator));
        assertFalse(codec.matchesEvaluator(config, new DefaultFitnessEvaluator(0, 0, 0)));
        assertFalse(codec.matchesEvaluator(configuration(), evaluator));
        assertEquals("{}", codec.engineConfig(" { \n } "));
    }
}
