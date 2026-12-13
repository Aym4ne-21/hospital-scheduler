package com.hospitalscheduler.experiments;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.FitnessBreakdown;
import com.hospitalscheduler.optimization.FitnessEvaluator;
import com.hospitalscheduler.optimization.OptimizationParameters;
import com.hospitalscheduler.optimization.OptimizationProblem;
import com.hospitalscheduler.optimization.OptimizationRequest;
import com.hospitalscheduler.optimization.OptimizationResult;
import com.hospitalscheduler.optimization.Optimizer;
import com.hospitalscheduler.optimization.RunControl;
import com.hospitalscheduler.optimization.StoppingPolicy;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

public final class ExperimentRunner {

    public static final List<Long> DEFAULT_TWENTY_SEEDS = List.of(
            1001L, 1002L, 1003L, 1004L, 1005L,
            1006L, 1007L, 1008L, 1009L, 1010L,
            1011L, 1012L, 1013L, 1014L, 1015L,
            1016L, 1017L, 1018L, 1019L, 1020L
    );

    public record ExperimentInstance(
            String name,
            LocalDate monday,
            OptimizationProblem problem,
            Schedule initialSchedule,
            Set<Long> lockedRequestIds,
            Double certifiedOptimumSoftCost
    ) {
        public ExperimentInstance {
            Objects.requireNonNull(name, "Instance name cannot be null");
            Objects.requireNonNull(monday, "Monday date cannot be null");
            Objects.requireNonNull(problem, "Problem cannot be null");
            Objects.requireNonNull(initialSchedule, "Initial schedule cannot be null");
            lockedRequestIds = Set.copyOf(Objects.requireNonNull(lockedRequestIds));
        }

        public int size() {
            return problem.getRequests().size();
        }
    }

    public record AlgorithmSpec(
            String algorithmId,
            String configLabel,
            Function<LocalDate, Optimizer> factory
    ) {
        public AlgorithmSpec {
            Objects.requireNonNull(algorithmId, "Algorithm ID cannot be null");
            Objects.requireNonNull(configLabel, "Config label cannot be null");
            Objects.requireNonNull(factory, "Optimizer factory cannot be null");
        }
    }

    public record ExperimentRunRow(
            String instanceName,
            int instanceSize,
            String algorithmId,
            String configLabel,
            long seed,
            boolean succeeded,
            String status,
            String stopReason,
            int hardViolations,
            double softCost,
            boolean feasible,
            int completedIterations,
            long evaluationCount,
            double activeElapsedMillis,
            double wallElapsedMillis,
            List<FitnessBreakdown> history,
            String errorMessage
    ) {
        public ExperimentRunRow {
            history = List.copyOf(Objects.requireNonNull(history));
        }
    }

    public record AlgorithmSummary(
            String instanceName,
            int instanceSize,
            String algorithmId,
            String configLabel,
            int rank,
            int totalRuns,
            int succeededRuns,
            int feasibleRuns,
            double feasibilityRate,
            StatisticsCalculator.Summary softCostSummary,
            StatisticsCalculator.Summary hardViolationsSummary,
            StatisticsCalculator.Summary runtimeMillisSummary,
            StatisticsCalculator.OptimumGap bestGap
    ) {
    }

    public List<ExperimentRunRow> runMatrix(
            List<ExperimentInstance> instances,
            List<AlgorithmSpec> algorithms,
            List<Long> seeds,
            FitnessEvaluator evaluator,
            StoppingPolicy budget) {

        Objects.requireNonNull(instances, "Instances cannot be null");
        Objects.requireNonNull(algorithms, "Algorithms cannot be null");
        Objects.requireNonNull(seeds, "Seeds cannot be null");
        Objects.requireNonNull(evaluator, "Evaluator cannot be null");
        Objects.requireNonNull(budget, "StoppingPolicy budget cannot be null");

        List<ExperimentRunRow> rows = new ArrayList<>();
        for (ExperimentInstance instance : instances) {
            for (AlgorithmSpec spec : algorithms) {
                for (long seed : seeds) {
                    rows.add(runSingle(instance, spec, seed, evaluator, budget));
                }
            }
        }
        return rows;
    }

    private ExperimentRunRow runSingle(
            ExperimentInstance instance,
            AlgorithmSpec spec,
            long seed,
            FitnessEvaluator evaluator,
            StoppingPolicy budget) {

        try {
            Optimizer optimizer = Objects.requireNonNull(spec.factory().apply(instance.monday()));
            OptimizationRequest request = new OptimizationRequest(
                    instance.problem(),
                    new OptimizationParameters(seed, budget.maxIterations()),
                    evaluator,
                    instance.initialSchedule(),
                    instance.lockedRequestIds(),
                    budget,
                    new RunControl()
            );

            OptimizationResult result = optimizer.optimize(request, progress -> { });
            FitnessBreakdown best = result.bestFitness();
            boolean feasible = best.hardViolations() == 0;

            return new ExperimentRunRow(
                    instance.name(),
                    instance.size(),
                    spec.algorithmId(),
                    spec.configLabel(),
                    seed,
                    true,
                    result.status().name(),
                    result.stopReason().name(),
                    best.hardViolations(),
                    best.softCost(),
                    feasible,
                    result.completedIterations(),
                    result.evaluationCount(),
                    result.activeElapsed().toNanos() / 1_000_000.0,
                    result.wallElapsed().toNanos() / 1_000_000.0,
                    result.history(),
                    ""
            );
        } catch (RuntimeException exception) {
            String message = exception.getMessage() != null
                    ? exception.getMessage()
                    : exception.getClass().getSimpleName();
            return new ExperimentRunRow(
                    instance.name(),
                    instance.size(),
                    spec.algorithmId(),
                    spec.configLabel(),
                    seed,
                    false,
                    "FAILED",
                    "EXCEPTION",
                    -1,
                    Double.NaN,
                    false,
                    0,
                    0L,
                    0.0,
                    0.0,
                    List.of(),
                    message
            );
        }
    }

    public List<AlgorithmSummary> summarizeAndRank(
            List<ExperimentRunRow> rows,
            Map<String, Double> certifiedOptimaByInstance) {

        Objects.requireNonNull(rows, "Rows cannot be null");
        Map<String, Double> optima = certifiedOptimaByInstance == null ? Map.of() : certifiedOptimaByInstance;

        Map<String, List<ExperimentRunRow>> byInstance = new LinkedHashMap<>();
        for (ExperimentRunRow row : rows) {
            byInstance.computeIfAbsent(row.instanceName(), key -> new ArrayList<>()).add(row);
        }

        List<AlgorithmSummary> allRanked = new ArrayList<>();
        for (Map.Entry<String, List<ExperimentRunRow>> instanceEntry : byInstance.entrySet()) {
            String instanceName = instanceEntry.getKey();
            Double certifiedOptimum = optima.get(instanceName);

            Map<String, List<ExperimentRunRow>> byCell = new LinkedHashMap<>();
            for (ExperimentRunRow row : instanceEntry.getValue()) {
                String cellKey = row.algorithmId() + "||" + row.configLabel();
                byCell.computeIfAbsent(cellKey, key -> new ArrayList<>()).add(row);
            }

            List<AlgorithmSummary> unranked = new ArrayList<>();
            for (List<ExperimentRunRow> cellRows : byCell.values()) {
                unranked.add(buildSummary(cellRows, certifiedOptimum));
            }

            // Deterministic ranking: higher feasibility rate, lower mean softCost, lower min softCost, alphabetical ID
            unranked.sort(Comparator
                    .comparingDouble(AlgorithmSummary::feasibilityRate).reversed()
                    .thenComparingDouble(s -> s.softCostSummary() == null ? Double.POSITIVE_INFINITY : s.softCostSummary().mean())
                    .thenComparingDouble(s -> s.softCostSummary() == null ? Double.POSITIVE_INFINITY : s.softCostSummary().min())
                    .thenComparing(AlgorithmSummary::algorithmId)
                    .thenComparing(AlgorithmSummary::configLabel));

            for (int i = 0; i < unranked.size(); i++) {
                AlgorithmSummary s = unranked.get(i);
                allRanked.add(new AlgorithmSummary(
                        s.instanceName(), s.instanceSize(), s.algorithmId(), s.configLabel(),
                        i + 1,
                        s.totalRuns(), s.succeededRuns(), s.feasibleRuns(), s.feasibilityRate(),
                        s.softCostSummary(), s.hardViolationsSummary(), s.runtimeMillisSummary(),
                        s.bestGap()
                ));
            }
        }
        return allRanked;
    }

    private AlgorithmSummary buildSummary(List<ExperimentRunRow> cellRows, Double certifiedOptimum) {
        ExperimentRunRow first = cellRows.get(0);
        int totalRuns = cellRows.size();
        int succeededRuns = 0;
        int feasibleRuns = 0;

        List<Double> feasibleSoftCosts = new ArrayList<>();
        List<Double> allSucceededSoftCosts = new ArrayList<>();
        List<Double> hardViolations = new ArrayList<>();
        List<Double> runtimes = new ArrayList<>();

        for (ExperimentRunRow row : cellRows) {
            if (!row.succeeded()) {
                continue;
            }
            succeededRuns++;
            allSucceededSoftCosts.add(row.softCost());
            hardViolations.add((double) row.hardViolations());
            runtimes.add(row.activeElapsedMillis());
            if (row.feasible()) {
                feasibleRuns++;
                feasibleSoftCosts.add(row.softCost());
            }
        }

        double feasibilityRate = totalRuns == 0 ? 0.0 : (double) feasibleRuns / totalRuns;
        List<Double> softCostSource = !feasibleSoftCosts.isEmpty() ? feasibleSoftCosts : allSucceededSoftCosts;

        StatisticsCalculator.Summary softSummary = softCostSource.isEmpty()
                ? null : StatisticsCalculator.summarize(softCostSource);
        StatisticsCalculator.Summary hardSummary = hardViolations.isEmpty()
                ? null : StatisticsCalculator.summarize(hardViolations);
        StatisticsCalculator.Summary timeSummary = runtimes.isEmpty()
                ? null : StatisticsCalculator.summarize(runtimes);

        StatisticsCalculator.OptimumGap bestGap = (feasibleRuns > 0 && softSummary != null)
                ? StatisticsCalculator.computeGap(0, softSummary.min(), certifiedOptimum)
                : StatisticsCalculator.OptimumGap.notApplicable();

        return new AlgorithmSummary(
                first.instanceName(),
                first.instanceSize(),
                first.algorithmId(),
                first.configLabel(),
                0,
                totalRuns,
                succeededRuns,
                feasibleRuns,
                feasibilityRate,
                softSummary,
                hardSummary,
                timeSummary,
                bestGap
        );
    }
}