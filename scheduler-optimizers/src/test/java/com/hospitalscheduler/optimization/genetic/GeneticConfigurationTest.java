package com.hospitalscheduler.optimization.genetic;

import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.config.*;
import com.hospitalscheduler.optimization.tabu.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static com.hospitalscheduler.optimization.genetic.GeneticTestInputs.*;
import static org.junit.jupiter.api.Assertions.*;

class GeneticConfigurationTest {
    private final OptimizationConfigurationCodec codec = new OptimizationConfigurationCodec();
    @Test void defaultsAndAllExplicitOptionsRoundTripThroughEnvelopeAndRegistry() {
        assertEquals(GeneticConfig.defaults(), OptimizationConfigurationCodec.geneticConfig("{}"));
        String engine = "{\"populationSize\":4,\"initialization\":\"RANDOM\",\"selection\":\"ROULETTE\",\"tournamentSize\":1,"
                + "\"crossover\":\"ONE_POINT\",\"crossoverProbability\":0,\"mutationProbability\":1,\"eliteCount\":0,"
                + "\"repairAttempts\":2,\"samplingAttempts\":3,\"localImprovementFraction\":0.5,\"localEvaluationQuota\":4}";
        var config = new OptimizationConfiguration("ga.v1", 42, 3, Optional.empty(), OptionalInt.empty(),
                new OptimizationConfiguration.Weights(1, 2, 3), "structural-seed.v1", engine);
        assertEquals(config, codec.decode(codec.encode(config)));
        var parsed = OptimizationConfigurationCodec.geneticConfig(config.engineConfigJson());
        assertEquals(GeneticConfig.Selection.ROULETTE, parsed.selection()); assertEquals(4, parsed.populationSize());
        var registry = OptimizerRegistry.implemented();
        assertInstanceOf(GeneticOptimizer.class, registry.create("ga.v1", MONDAY, config.engineConfigJson()));
        assertNotSame(registry.create("ga.v1", MONDAY, "{}"), registry.create("ga.v1", MONDAY, "{}"));
        assertEquals("Greedy", registry.create("greedy.v1", MONDAY, "{}").getName());
        // Preserve Ilyass's independently composable registration and settings.
        var tabu = new OptimizerRegistry(List.of(TabuSearchOptimizer.registration()));
        assertInstanceOf(TabuSearchOptimizer.class, tabu.create("tabu.v1", MONDAY, "{\"tenure\":3}"));
    }
    @Test void rejectsUnknownDuplicateMistypedAndOutOfRangeOptions() {
        for (String json : List.of("{\"unknown\":1}", "{\"populationSize\":2,\"populationSize\":3}",
                "{\"populationSize\":0}", "{\"populationSize\":10001}", "{\"populationSize\":1.5}",
                "{\"populationSize\":2147483648}", "{\"populationSize\":null}", "{\"selection\":\"invalid\"}",
                "{\"mutationProbability\":1.1}", "{\"mutationProbability\":-0.1}", "{\"mutationProbability\":1e-999}",
                "{\"crossoverProbability\":1e999}", "{\"eliteCount\":31}", "{\"repairAttempts\":-1}",
                "{\"samplingAttempts\":0}", "{\"tournamentSize\":0}", "{\"localEvaluationQuota\":-1}",
                "{\"localImprovementFraction\":2}", "[]")) {
            assertThrows(IllegalArgumentException.class, () -> OptimizationConfigurationCodec.geneticConfig(json), json);
        }
        assertThrows(IllegalArgumentException.class, () -> new GeneticConfig(2, GeneticConfig.Initialization.RANDOM,
                GeneticConfig.Selection.TOURNAMENT, 1, GeneticConfig.Crossover.UNIFORM, Double.NaN, 0, 0, 0, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> codec.engineConfig("greedy.v1", "{\"populationSize\":3}"));
    }
}
