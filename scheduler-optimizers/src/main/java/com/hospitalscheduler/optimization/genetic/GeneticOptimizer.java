package com.hospitalscheduler.optimization.genetic;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.common.EvaluatedSchedule;
import com.hospitalscheduler.optimization.config.OptimizationConfigurationCodec;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import com.hospitalscheduler.repository.ScheduleSnapshot;
import java.time.LocalDate;
import java.util.*;
import java.util.random.RandomGenerator;

/** Generational GA with immutable Schedule chromosomes and one shared run budget. */
public final class GeneticOptimizer implements Optimizer {
    private final LocalDate monday;
    private final GeneticConfig config;
    private final LocalImprover improver;

    public GeneticOptimizer(LocalDate monday) { this(monday, GeneticConfig.defaults()); }
    public GeneticOptimizer(LocalDate monday, GeneticConfig config) { this(monday, config, null); }
    /** Optional local-search composition seam; no HC or memetic policy is implemented here. */
    public GeneticOptimizer(LocalDate monday, GeneticConfig config, LocalImprover improver) {
        com.hospitalscheduler.repository.HospitalWeek.requireMonday(monday);
        this.monday = monday; this.config = Objects.requireNonNull(config); this.improver = improver;
    }
    public static OptimizerRegistry.Registration<GeneticConfig> registration() {
        return new OptimizerRegistry.Registration<>(new ScheduleSnapshot.Algorithm("ga.v1", "Genetic Algorithm", "1"),
                OptimizationConfigurationCodec::geneticConfig, GeneticOptimizer::new);
    }
    @Override public String getName() { return "Genetic Algorithm"; }

    @Override public OptimizationResult optimize(OptimizationRequest request, ProgressListener listener) {
        Objects.requireNonNull(request); Objects.requireNonNull(listener);
        new GreedyScheduleConstructor(monday).validateSeed(request.problem(), request.initialSchedule());
        EvaluatedSchedule baseline = new EvaluatedSchedule(request.initialSchedule(),
                request.fitnessEvaluator().evaluate(request.problem(), request.initialSchedule()));
        OptimizationRunTracker tracker = OptimizationRunTracker.start(UUID.randomUUID(), request.runControl(),
                baseline.schedule(), baseline.fitness(), listener);
        Neighborhood neighborhood = new Neighborhood(monday);
        Random random = new Random(request.parameters().seed());
        LocalSearchContext context = LocalSearchContext.bounded(request, neighborhood, random, tracker, Long.MAX_VALUE);
        List<EvaluatedSchedule> population = PopulationFactory.create(baseline, config, monday, context, request.fitnessEvaluator(), tracker);
        while (context.checkpoint()) {
            var selection = new GeneticOperators.SelectionPool(population, config);
            List<EvaluatedSchedule> next = new ArrayList<>(GeneticOperators.elites(population, config.eliteCount()));
            List<EvaluatedSchedule> children = new ArrayList<>();
            while (next.size() + children.size() < config.populationSize() && context.checkpoint()) {
                Schedule child = selection.select(random).schedule();
                if (random.nextDouble() < config.crossoverProbability()) {
                    child = GeneticOperators.crossover(child, selection.select(random).schedule(),
                            request.lockedRequestIds(), config.crossover(), random, context::checkpoint);
                }
                if (random.nextDouble() < config.mutationProbability()) child = GeneticOperators.mutate(child, context, config.samplingAttempts());
                Optional<EvaluatedSchedule> evaluated = context.evaluate(child);
                if (evaluated.isEmpty()) break;
                children.add(ScheduleRepair.repair(evaluated.get(), context, config.repairAttempts(), config.samplingAttempts()));
            }
            if (!context.checkpoint()) break;
            children.sort(GeneticOperators.ORDER);
            if (improver != null && config.localEvaluationQuota() > 0) {
                int count = (int) Math.ceil(children.size() * config.localImprovementFraction());
                for (int i = 0; i < count && context.checkpoint(); i++) {
                    EvaluatedSchedule initial = children.get(i);
                    CheckedContext local = new CheckedContext(LocalSearchContext.bounded(request, neighborhood, random,
                            tracker, config.localEvaluationQuota()), initial);
                    EvaluatedSchedule improved = Objects.requireNonNull(improver.improve(initial, local));
                    if (!local.scored.contains(improved) || initial.fitness().isBetterThan(improved.fitness()))
                        throw new IllegalArgumentException("Local improver must return a scored, non-worse child from its context");
                    children.set(i, improved);
                }
            }
            if (!context.checkpoint()) break;
            next.addAll(children); population = next;
            tracker.completeIteration();
        }
        OptimizationStatus status = tracker.bestFitness().hardViolations() == 0
                ? OptimizationStatus.FEASIBLE : OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND;
        return tracker.finish(status, context.stopReason().orElse(StoppingPolicy.StopReason.COMPLETED));
    }
    /** Records provenance without rescoring, starting another run or charging evaluations twice. */
    private static final class CheckedContext implements LocalSearchContext {
        private final LocalSearchContext delegate;
        private final Set<EvaluatedSchedule> scored = new HashSet<>();
        CheckedContext(LocalSearchContext delegate, EvaluatedSchedule initial) { this.delegate = delegate; scored.add(initial); }
        @Override public OptimizationProblem problem() { return delegate.problem(); }
        @Override public Set<Long> lockedRequestIds() { return delegate.lockedRequestIds(); }
        @Override public Neighborhood neighborhood() { return delegate.neighborhood(); }
        @Override public RandomGenerator random() { return delegate.random(); }
        @Override public boolean checkpoint() { return delegate.checkpoint(); }
        @Override public Optional<EvaluatedSchedule> evaluate(Schedule schedule) {
            Optional<EvaluatedSchedule> evaluated = delegate.evaluate(schedule); evaluated.ifPresent(scored::add); return evaluated;
        }
        @Override public long evaluationCount() { return delegate.evaluationCount(); }
        @Override public Optional<StoppingPolicy.StopReason> stopReason() { return delegate.stopReason(); }
    }
}
