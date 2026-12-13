package com.hospitalscheduler.optimization;

import com.hospitalscheduler.optimization.branchandbound.BranchAndBoundOptimizer;

import com.hospitalscheduler.optimization.greedy.*;
import com.hospitalscheduler.optimization.genetic.GeneticOptimizer;
import com.hospitalscheduler.optimization.hillClimbing.HillClimbingOptimizer;
import com.hospitalscheduler.optimization.tabu.TabuSearchOptimizer;
import com.hospitalscheduler.optimization.config.OptimizationConfigurationCodec;
import com.hospitalscheduler.repository.ScheduleSnapshot;
import java.time.LocalDate;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;

/** Headless, immutable catalog. Each registration parses a typed engine configuration. */
public final class OptimizerRegistry {
    public record Registration<C>(ScheduleSnapshot.Algorithm algorithm, Function<String, C> parseConfig,
                                   BiFunction<LocalDate, C, Optimizer> factory) {
        public Registration { Objects.requireNonNull(algorithm); Objects.requireNonNull(parseConfig); Objects.requireNonNull(factory); }
        private Optimizer create(LocalDate monday, String json) {
            return Objects.requireNonNull(factory.apply(monday, Objects.requireNonNull(parseConfig.apply(json))));
        }
    }
    private final Map<String, Registration<?>> registrations;
    public OptimizerRegistry(Collection<Registration<?>> registrations) {
        Map<String, Registration<?>> catalog = new TreeMap<>();
        for (Registration<?> registration : registrations) {
            if (catalog.putIfAbsent(registration.algorithm().code(), registration) != null) throw new IllegalArgumentException("Duplicate algorithm ID");
        }
        this.registrations = Collections.unmodifiableMap(catalog);
    }
    public List<ScheduleSnapshot.Algorithm> algorithms() { return registrations.values().stream().map(Registration::algorithm).toList(); }
    public ScheduleSnapshot.Algorithm algorithm(String algorithmId) { return registration(algorithmId).algorithm(); }
    public Optimizer create(String algorithmId, LocalDate monday, String engineConfigJson) {
        Objects.requireNonNull(monday); Objects.requireNonNull(engineConfigJson);
        com.hospitalscheduler.repository.HospitalWeek.requireMonday(monday);
        return registration(algorithmId).create(monday, engineConfigJson);
    }
    private Registration<?> registration(String id) {
        Registration<?> registration = registrations.get(Objects.requireNonNull(id));
        if (registration == null) throw new IllegalArgumentException("Algorithm is not registered: " + id);
        return registration;
    }
    /** Existing engines only. Registration does not certify their functional contract compliance. */
    public static OptimizerRegistry implemented() {
        return new OptimizerRegistry(List.of(
                new Registration<>(new ScheduleSnapshot.Algorithm("greedy.v1", "Greedy", "1"), OptimizerRegistry::noConfig,
                        (LocalDate monday, NoConfig config) -> new GreedyOptimizer(new GreedyScheduleConstructor(monday))),
                new Registration<>(new ScheduleSnapshot.Algorithm("bb.v1", "Branch and Bound", "1"), OptimizerRegistry::noConfig,
                        (LocalDate monday, NoConfig config) -> new BranchAndBoundOptimizer(monday)),
                GeneticOptimizer.registration(),
                new Registration<>(new ScheduleSnapshot.Algorithm("memetic.v1", "Memetic Algorithm", "1"),
                        OptimizationConfigurationCodec::geneticConfig,
                        (LocalDate monday, com.hospitalscheduler.optimization.genetic.GeneticConfig config) ->
                                new GeneticOptimizer(monday, config, new com.hospitalscheduler.optimization.hillClimbing.HillClimbingLocalImprover())),
                new Registration<>(new ScheduleSnapshot.Algorithm("hc.v1", "Hill Climbing", "1"),
                        OptimizationConfigurationCodec::hillClimbingConfig,
                        (LocalDate monday, OptimizationConfigurationCodec.HillClimbingSettings config) ->
                                new HillClimbingOptimizer(new Neighborhood(monday), config.strategy(), config.maxRestarts(), config.restartSteps())),
                TabuSearchOptimizer.registration(),
                new Registration<>(new ScheduleSnapshot.Algorithm("sa.v1", "Simulated Annealing", "1"),
                        OptimizationConfigurationCodec::annealingConfig,
                        (LocalDate monday, OptimizationConfigurationCodec.AnnealingSettings config) -> config.create().forWeek(monday))));
    }
    public enum NoConfig { INSTANCE }
    private static NoConfig noConfig(String json) {
        if (!json.matches("\\{[ \\t\\r\\n]*}")) throw new IllegalArgumentException("This engine accepts only an empty JSON object");
        return NoConfig.INSTANCE;
    }
}
