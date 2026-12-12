package com.hospitalscheduler.optimization.genetic;

import java.util.Objects;

/** Effective GA settings; a parent iteration is one completed generation. */
public record GeneticConfig(int populationSize, Initialization initialization, Selection selection,
        int tournamentSize, Crossover crossover, double crossoverProbability, double mutationProbability,
        int eliteCount, int repairAttempts, int samplingAttempts, double localImprovementFraction,
        int localEvaluationQuota) {
    public enum Initialization { RANDOM, GREEDY, MIXED }
    public enum Selection { TOURNAMENT, ROULETTE }
    public enum Crossover { ONE_POINT, UNIFORM }

    public GeneticConfig {
        Objects.requireNonNull(initialization); Objects.requireNonNull(selection); Objects.requireNonNull(crossover);
        if (populationSize < 1 || populationSize > 10000 || tournamentSize < 1 || tournamentSize > 10000
                || eliteCount < 0 || eliteCount > populationSize || repairAttempts < 0 || repairAttempts > 1000000
                || samplingAttempts < 1 || samplingAttempts > 1000000 || localEvaluationQuota < 0 || localEvaluationQuota > 1000000)
            throw new IllegalArgumentException("Invalid genetic population, operator or evaluation budget");
        probability(crossoverProbability); probability(mutationProbability); probability(localImprovementFraction);
    }
    private static void probability(double value) {
        if (!Double.isFinite(value) || value < 0 || value > 1) throw new IllegalArgumentException("Probability must be in [0,1]");
    }
    public static GeneticConfig defaults() {
        return new GeneticConfig(30, Initialization.MIXED, Selection.TOURNAMENT, 3, Crossover.UNIFORM,
                0.8, 0.2, 2, 32, 16, 0.2, 20);
    }
}
