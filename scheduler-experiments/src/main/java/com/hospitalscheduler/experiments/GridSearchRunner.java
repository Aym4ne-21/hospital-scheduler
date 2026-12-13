package com.hospitalscheduler.experiments;

import com.hospitalscheduler.optimization.FitnessEvaluator;
import com.hospitalscheduler.optimization.StoppingPolicy;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Evaluates a bounded grid of algorithm configurations on a dedicated tuning instance
 * (kept separate from the final comparison instances) and selects the top-ranked configuration.
 */
public final class GridSearchRunner {

    public record GridSearchResult(
            ExperimentRunner.AlgorithmSummary bestConfig,
            List<ExperimentRunner.AlgorithmSummary> rankedConfigs,
            List<ExperimentRunner.ExperimentRunRow> rawRuns
    ) {
    }

    private final ExperimentRunner experimentRunner;

    public GridSearchRunner() {
        this(new ExperimentRunner());
    }

    public GridSearchRunner(ExperimentRunner experimentRunner) {
        this.experimentRunner = Objects.requireNonNull(experimentRunner, "ExperimentRunner cannot be null");
    }

    public GridSearchResult tune(
            ExperimentRunner.ExperimentInstance tuningInstance,
            List<ExperimentRunner.AlgorithmSpec> candidateGrid,
            List<Long> tuningSeeds,
            FitnessEvaluator evaluator,
            StoppingPolicy budget) {

        Objects.requireNonNull(tuningInstance, "Tuning instance cannot be null");
        Objects.requireNonNull(candidateGrid, "Candidate grid cannot be null");
        if (candidateGrid.isEmpty()) {
            throw new IllegalArgumentException("Candidate grid must not be empty");
        }

        List<ExperimentRunner.ExperimentRunRow> rawRuns = experimentRunner.runMatrix(
                List.of(tuningInstance),
                candidateGrid,
                tuningSeeds,
                evaluator,
                budget
        );

        Map<String, Double> optima = tuningInstance.certifiedOptimumSoftCost() == null
                ? Map.of()
                : Map.of(tuningInstance.name(), tuningInstance.certifiedOptimumSoftCost());

        List<ExperimentRunner.AlgorithmSummary> ranked = experimentRunner.summarizeAndRank(rawRuns, optima);
        return new GridSearchResult(ranked.get(0), List.copyOf(ranked), List.copyOf(rawRuns));
    }
}