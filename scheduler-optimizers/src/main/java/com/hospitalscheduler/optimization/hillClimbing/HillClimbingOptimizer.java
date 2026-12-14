package com.hospitalscheduler.optimization.hillClimbing;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.FitnessBreakdown;
import com.hospitalscheduler.optimization.MoveDescriptor;
import com.hospitalscheduler.optimization.Neighborhood;
import com.hospitalscheduler.optimization.OptimizationRequest;
import com.hospitalscheduler.optimization.OptimizationResult;
import com.hospitalscheduler.optimization.OptimizationRunTracker;
import com.hospitalscheduler.optimization.OptimizationStatus;
import com.hospitalscheduler.optimization.Optimizer;
import com.hospitalscheduler.optimization.ProgressListener;
import com.hospitalscheduler.optimization.StoppingPolicy.StopReason;

import java.time.LocalDate;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.random.RandomGenerator;

public final class HillClimbingOptimizer implements Optimizer {

    public enum SelectionStrategy {
        STEEPEST_DESCENT,
        FIRST_IMPROVEMENT
    }

    @FunctionalInterface
    interface NeighborhoodProvider {
        Iterator<MoveDescriptor> enumerate(OptimizationRequest request, Schedule current, BooleanSupplier checkpoint);
    }

    @FunctionalInterface
    interface RestartProvider {
        Schedule restart(OptimizationRequest request, RandomGenerator random, BooleanSupplier checkpoint);
    }

    private static final int DEFAULT_RESTART_STEPS = 4;
    private static final int SAMPLE_ATTEMPTS_PER_STEP = 16;

    private final SelectionStrategy strategy;
    private final int maxRestarts;
    private final NeighborhoodProvider neighborhoodProvider;
    private final RestartProvider restartProvider;

    public HillClimbingOptimizer(LocalDate monday) {
        this(monday, SelectionStrategy.STEEPEST_DESCENT, 0);
    }

    public HillClimbingOptimizer(LocalDate monday, SelectionStrategy strategy, int maxRestarts) {
        this(new Neighborhood(monday), strategy, maxRestarts, DEFAULT_RESTART_STEPS);
    }

    public HillClimbingOptimizer(
            Neighborhood neighborhood,
            SelectionStrategy strategy,
            int maxRestarts,
            int restartSteps) {
        this(
                strategy,
                maxRestarts,
                (request, current, checkpoint) -> Objects.requireNonNull(neighborhood).enumerate(
                        request.problem(), current, request.lockedRequestIds(), checkpoint),
                (request, random, checkpoint) -> randomRestart(
                        Objects.requireNonNull(neighborhood), request, random, restartSteps, checkpoint)
        );
        if (restartSteps < 1) {
            throw new IllegalArgumentException("restartSteps must be positive");
        }
    }

    HillClimbingOptimizer(Function<Schedule, List<MoveDescriptor>> neighborhood) {
        this(SelectionStrategy.STEEPEST_DESCENT, neighborhood);
    }

    HillClimbingOptimizer(SelectionStrategy strategy, Function<Schedule, List<MoveDescriptor>> neighborhood) {
        this(
                strategy,
                0,
                (request, current, checkpoint) -> Objects.requireNonNull(neighborhood).apply(current).iterator(),
                (request, random, checkpoint) -> request.initialSchedule()
        );
    }

    HillClimbingOptimizer(
            SelectionStrategy strategy,
            int maxRestarts,
            NeighborhoodProvider neighborhoodProvider,
            RestartProvider restartProvider) {
        if (maxRestarts < 0) {
            throw new IllegalArgumentException("maxRestarts must be nonnegative");
        }
        this.strategy = Objects.requireNonNull(strategy, "Selection strategy cannot be null");
        this.maxRestarts = maxRestarts;
        this.neighborhoodProvider = Objects.requireNonNull(neighborhoodProvider, "Neighborhood provider cannot be null");
        this.restartProvider = Objects.requireNonNull(restartProvider, "Restart provider cannot be null");
    }

    @Override
    public String getName() {
        String baseName = strategy == SelectionStrategy.FIRST_IMPROVEMENT
                ? "Hill Climbing (First Improvement)"
                : "Hill Climbing (Steepest Descent)";
        return maxRestarts > 0 ? baseName + " + Restarts" : baseName;
    }

    @Override
    public OptimizationResult optimize(OptimizationRequest request, ProgressListener listener) {
        Objects.requireNonNull(request, "Optimization request cannot be null");
        Objects.requireNonNull(listener, "Progress listener cannot be null");

        var problem = request.problem();
        var evaluator = request.fitnessEvaluator();
        Random random = new Random(request.parameters().seed());

        Schedule current = request.initialSchedule();
        FitnessBreakdown currentFitness = evaluator.evaluate(problem, current);
        var tracker = OptimizationRunTracker.start(
                UUID.randomUUID(), request.runControl(), current, currentFitness, listener);
        var checker = new StopChecker(request, tracker);

        int restartsDone = 0;

        while (true) {
            if (!checker.checkpoint()) {
                return finish(tracker, checker.reason.orElseThrow());
            }

            Schedule bestNeighbor = current;
            FitnessBreakdown bestNeighborFitness = currentFitness;

            Iterator<MoveDescriptor> moves = neighborhoodProvider.enumerate(request, current, checker::checkpoint);
            while (moves.hasNext()) {
                if (!checker.checkpoint()) {
                    return finish(tracker, checker.reason.orElseThrow());
                }

                MoveDescriptor move = moves.next();
                Schedule candidate = move.applyTo(current, problem, request.lockedRequestIds());
                FitnessBreakdown candidateFitness = evaluator.evaluate(problem, candidate);
                tracker.recordEvaluation(candidate, candidateFitness);

                if (candidateFitness.isBetterThan(bestNeighborFitness)) {
                    bestNeighbor = candidate;
                    bestNeighborFitness = candidateFitness;
                    if (strategy == SelectionStrategy.FIRST_IMPROVEMENT) {
                        break;
                    }
                }
            }

            if (checker.reason.isPresent()) {
                return finish(tracker, checker.reason.get());
            }

            tracker.completeIteration();
            if (bestNeighbor == current) {
                if (!checker.checkpoint()) {
                    return finish(tracker, checker.reason.orElseThrow());
                }
                if (restartsDone < maxRestarts) {
                    restartsDone++;
                    current = restartProvider.restart(request, random, checker::checkpoint);
                    if (checker.reason.isPresent()) {
                        return finish(tracker, checker.reason.get());
                    }
                    currentFitness = evaluator.evaluate(problem, current);
                    // Tracker retains the global best across all restarts even if the new start is worse
                    tracker.recordEvaluation(current, currentFitness);
                    continue;
                }
                return finish(tracker, StopReason.LOCAL_OPTIMUM);
            }

            current = bestNeighbor;
            currentFitness = bestNeighborFitness;
        }
    }

    private static Schedule randomRestart(
            Neighborhood neighborhood,
            OptimizationRequest request,
            RandomGenerator random,
            int steps,
            BooleanSupplier checkpoint) {
        Schedule perturbed = request.initialSchedule();
        for (int step = 0; step < steps; step++) {
            Optional<MoveDescriptor> sampled = neighborhood.sample(
                    request.problem(), perturbed, request.lockedRequestIds(),
                    random, SAMPLE_ATTEMPTS_PER_STEP, checkpoint);
            if (sampled.isEmpty()) {
                break;
            }
            perturbed = sampled.get().applyTo(perturbed, request.problem(), request.lockedRequestIds());
        }
        return perturbed;
    }

    private static OptimizationResult finish(OptimizationRunTracker tracker, StopReason reason) {
        var status = tracker.bestFitness().hardViolations() == 0
                ? OptimizationStatus.FEASIBLE
                : OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND;
        return tracker.finish(status, reason);
    }

    private static final class StopChecker {
        private final OptimizationRequest request;
        private final OptimizationRunTracker tracker;
        private Optional<StopReason> reason = Optional.empty();

        private StopChecker(OptimizationRequest request, OptimizationRunTracker tracker) {
            this.request = request;
            this.tracker = tracker;
        }

        private boolean checkpoint() {
            if (reason.isPresent()) {
                return false;
            }
            reason = limits();
            if (reason.isPresent()) {
                return false;
            }
            if (Thread.currentThread().isInterrupted()) {
                reason = Optional.of(StopReason.INTERRUPTED);
                return false;
            }
            try {
                boolean proceed = request.runControl().checkpoint();
                if (Thread.currentThread().isInterrupted()) {
                    reason = Optional.of(StopReason.INTERRUPTED);
                } else if (!proceed) {
                    reason = Optional.of(StopReason.CANCELLED);
                } else {
                    reason = limits();
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                reason = Optional.of(StopReason.INTERRUPTED);
            }
            return reason.isEmpty();
        }

        private Optional<StopReason> limits() {
            return request.stoppingPolicy().stopReason(
                    tracker.completedIterations(),
                    tracker.lastImprovementIteration(),
                    request.runControl().activeTime()
            );
        }
    }
}