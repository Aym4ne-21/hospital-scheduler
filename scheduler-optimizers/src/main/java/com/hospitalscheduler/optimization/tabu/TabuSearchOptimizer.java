package com.hospitalscheduler.optimization.tabu;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.common.EvaluatedSchedule;
import com.hospitalscheduler.repository.ScheduleSnapshot;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;

/** Best admissible neighbor search with inverse-move memory and seeded diversification. */
public final class TabuSearchOptimizer implements Optimizer {
    private final Neighborhood neighborhood;
    private final TabuSearchConfig config;

    public TabuSearchOptimizer(LocalDate monday) {
        this(monday, TabuSearchConfig.defaults());
    }

    public TabuSearchOptimizer(LocalDate monday, TabuSearchConfig config) {
        neighborhood = new Neighborhood(monday);
        this.config = Objects.requireNonNull(config);
    }

    /** Ready for the shared catalog's integration; each factory call creates a fresh engine. */
    public static OptimizerRegistry.Registration<TabuSearchConfig> registration() {
        return new OptimizerRegistry.Registration<>(new ScheduleSnapshot.Algorithm("tabu.v1", "Tabu Search", "1"),
                TabuSearchConfig::fromJson, TabuSearchOptimizer::new);
    }

    @Override
    public String getName() {
        return "Tabu Search";
    }

    @Override
    public OptimizationResult optimize(OptimizationRequest request, ProgressListener listener) {
        Objects.requireNonNull(request);
        Objects.requireNonNull(listener);
        // Validate structure before scoring, even when the iteration budget is zero.
        neighborhood.enumerate(request.problem(), request.initialSchedule(), request.lockedRequestIds(), () -> false);
        return new Search(request, listener).run();
    }

    private final class Search {
        private final OptimizationRequest request;
        private final OptimizationRunTracker tracker;
        private final TabuList tabu = new TabuList(config.tenure());
        private final Random random;
        private Schedule current;
        private StoppingPolicy.StopReason stopReason;
        private int lastDiversification;

        private Search(OptimizationRequest request, ProgressListener listener) {
            this.request = request;
            current = request.initialSchedule();
            random = new Random(request.parameters().seed());
            tracker = OptimizationRunTracker.start(UUID.randomUUID(), request.runControl(), current,
                    request.fitnessEvaluator().evaluate(request.problem(), current), listener);
        }

        private OptimizationResult run() {
            while (checkpoint()) {
                int iteration = tracker.completedIterations();
                tabu.expire(iteration);
                boolean diversify = config.diversification()
                        && iteration - Math.max(tracker.lastImprovementIteration(), lastDiversification)
                        >= config.diversificationAfter();
                if (diversify) {
                    tabu.clear();
                    lastDiversification = iteration;
                }
                Choice choice = chooseNeighbor(diversify);
                if (stopReason != null) break;
                if (choice != null) {
                    tabu.remember(TabuList.inverse(choice.move(), current), iteration);
                    current = choice.evaluated().schedule();
                }
                // A scan with only tabu neighbors still ages the memory.
                tracker.completeIteration();
            }
            OptimizationStatus status = tracker.bestFitness().hardViolations() == 0
                    ? OptimizationStatus.FEASIBLE : OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND;
            return tracker.finish(status, stopReason);
        }

        private Choice chooseNeighbor(boolean diversify) {
            var moves = neighborhood.enumerate(request.problem(), current, request.lockedRequestIds(), this::checkpoint);
            Choice best = null;
            int admissible = 0;
            boolean hasMoves = false;
            while (moves.hasNext() && checkpoint()) {
                hasMoves = true;
                MoveDescriptor move = moves.next();
                if (!config.aspiration() && tabu.contains(move, tracker.completedIterations())) continue;
                Schedule candidate = move.applyTo(current, request.problem(), request.lockedRequestIds());
                FitnessBreakdown fitness = request.fitnessEvaluator().evaluate(request.problem(), candidate);
                boolean allowed = tabu.allows(move, tracker.completedIterations(), config.aspiration(),
                        fitness, tracker.bestFitness());
                // A rejected tabu candidate cannot improve the best when aspiration is enabled.
                tracker.recordEvaluation(candidate, fitness);
                if (!checkpoint()) return null;
                if (!allowed) continue;
                admissible++;
                if (best == null || (diversify ? random.nextInt(admissible) == 0
                        : fitness.isBetterThan(best.evaluated().fitness()))) {
                    best = new Choice(move, new EvaluatedSchedule(candidate, fitness));
                }
            }
            if (!hasMoves && stopReason == null) stopReason = StoppingPolicy.StopReason.COMPLETED;
            return best;
        }

        private boolean checkpoint() {
            if (stopReason != null) return false;
            stopReason = limits();
            if (stopReason != null) return false;
            if (Thread.currentThread().isInterrupted()) {
                stopReason = StoppingPolicy.StopReason.INTERRUPTED;
                return false;
            }
            try {
                if (!request.runControl().checkpoint()) stopReason = StoppingPolicy.StopReason.CANCELLED;
                else if (Thread.currentThread().isInterrupted()) stopReason = StoppingPolicy.StopReason.INTERRUPTED;
                else stopReason = limits();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                stopReason = StoppingPolicy.StopReason.INTERRUPTED;
            }
            return stopReason == null;
        }

        private StoppingPolicy.StopReason limits() {
            return request.stoppingPolicy().stopReason(tracker.completedIterations(),
                    tracker.lastImprovementIteration(), request.runControl().activeTime()).orElse(null);
        }
    }

    private record Choice(MoveDescriptor move, EvaluatedSchedule evaluated) { }
}
