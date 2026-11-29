package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Schedule;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class OptimizationRunTracker {
    private final UUID runId;
    private final RunControl control;
    private final ProgressListener listener;
    private final List<FitnessBreakdown> history = new ArrayList<>();

    private Schedule bestSchedule;
    private FitnessBreakdown bestFitness;
    private int completedIterations;
    private int lastImprovementIteration;
    private boolean improvedThisIteration;
    private long evaluationCount = 1;
    private long publishedEvaluationCount;

    private OptimizationRunTracker(UUID runId, RunControl control, Schedule initialSchedule,
                                   FitnessBreakdown initialFitness, ProgressListener listener) {
        this.runId = Objects.requireNonNull(runId);
        this.control = Objects.requireNonNull(control);
        this.listener = Objects.requireNonNull(listener);
        bestSchedule = Objects.requireNonNull(initialSchedule);
        bestFitness = Objects.requireNonNull(initialFitness);
    }

    public static OptimizationRunTracker start(UUID runId, RunControl control, Schedule initialSchedule,
                                               FitnessBreakdown initialFitness, ProgressListener listener) {
        var tracker = new OptimizationRunTracker(runId, control, initialSchedule, initialFitness, listener);
        tracker.publishProgress();
        return tracker;
    }

    public void recordEvaluation(Schedule candidate, FitnessBreakdown fitness) {
        Objects.requireNonNull(candidate);
        Objects.requireNonNull(fitness);
        evaluationCount++;
        if (fitness.isBetterThan(bestFitness)) {
            bestSchedule = candidate;
            bestFitness = fitness;
            improvedThisIteration = true;
        }
    }

    public void completeIteration() {
        completedIterations++;
        if (improvedThisIteration) {
            lastImprovementIteration = completedIterations;
            improvedThisIteration = false;
        }
        publishProgress();
    }

    public int completedIterations() {
        return completedIterations;
    }

    public int lastImprovementIteration() {
        return lastImprovementIteration;
    }

    public FitnessBreakdown bestFitness() {
        return bestFitness;
    }

    public OptimizationResult finish(OptimizationStatus status, StoppingPolicy.StopReason stopReason) {
        Objects.requireNonNull(status);
        Objects.requireNonNull(stopReason);
        if (evaluationCount != publishedEvaluationCount) {
            publishProgress();
        }
        var activeElapsed = control.activeTime();
        var wallElapsed = control.wallTime();
        return new OptimizationResult(bestSchedule, bestFitness, history, status, stopReason,
                completedIterations, evaluationCount, activeElapsed, wallElapsed);
    }

    private void publishProgress() {
        var details = new OptimizationProgress.RunDetails(runId, evaluationCount, control.activeTime(), bestSchedule);
        history.add(bestFitness);
        publishedEvaluationCount = evaluationCount;
        listener.onProgress(new OptimizationProgress(completedIterations, bestFitness, Optional.of(details)));
    }
}
