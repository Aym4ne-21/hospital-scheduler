package com.hospitalscheduler.optimization;

import com.hospitalscheduler.optimization.config.*;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class OptimizationConfigurationCodecTest {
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
