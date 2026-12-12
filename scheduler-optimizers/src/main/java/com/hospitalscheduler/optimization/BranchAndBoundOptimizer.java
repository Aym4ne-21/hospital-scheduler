package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.Schedule;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Depth-first exact search on the selected week's 15-minute grid. */
public final class BranchAndBoundOptimizer implements Optimizer {
    private final LocalDate monday;

    public BranchAndBoundOptimizer(LocalDate monday) {
        this.monday = Objects.requireNonNull(monday, "Week start is required");
        if (monday.getDayOfWeek() != DayOfWeek.MONDAY) {
            throw new IllegalArgumentException("Week start must be a Monday");
        }
    }

    @Override
    public String getName() {
        return "Branch and Bound";
    }

    @Override
    public OptimizationResult optimize(OptimizationRequest request, ProgressListener listener) {
        Objects.requireNonNull(request);
        return optimize(request, request.fitnessEvaluator().evaluate(request.problem(), request.initialSchedule()), listener);
    }

    /** The supplied fitness must score the initial schedule with this request's problem and evaluator. */
    public OptimizationResult optimize(OptimizationRequest request, FitnessBreakdown initialFitness,
                                       ProgressListener listener) {
        Objects.requireNonNull(request);
        Objects.requireNonNull(initialFitness);
        Objects.requireNonNull(listener);
        if (!request.lockedRequestIds().isEmpty()) {
            throw new IllegalArgumentException("Branch-and-bound requires an empty set of locked request IDs");
        }
        var tracker = OptimizationRunTracker.start(UUID.randomUUID(), request.runControl(),
                request.initialSchedule(), initialFitness, listener);
        return new Search(request, tracker).run();
    }

    /** Mutable search state is local to one run, so optimizer instances can be reused. */
    private final class Search {
        private final OptimizationRequest request;
        private final OptimizationRunTracker tracker;
        private final List<List<Appointment>> domains = new ArrayList<>();
        private StoppingPolicy.StopReason stopReason;

        private Search(OptimizationRequest request, OptimizationRunTracker tracker) {
            this.request = request;
            this.tracker = tracker;
        }

        private OptimizationResult run() {
            try {
                if (!stopped()) {
                    prepareDomains();
                    search(0, new ArrayList<>());
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                stopReason = StoppingPolicy.StopReason.INTERRUPTED;
            }
            boolean exhausted = stopReason == null;
            boolean feasible = tracker.bestFitness().hardViolations() == 0;
            OptimizationStatus status = feasible
                    ? (exhausted ? OptimizationStatus.OPTIMAL : OptimizationStatus.FEASIBLE)
                    : (exhausted ? OptimizationStatus.INFEASIBLE : OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND);
            return tracker.finish(status, exhausted ? StoppingPolicy.StopReason.EXHAUSTIVE_SEARCH : stopReason);
        }

        private void prepareDomains() throws InterruptedException {
            var byRequest = AssignmentDomains.build(request.problem(), monday);
            for (var appointmentRequest : request.problem().getRequests()) {
                if (stopped()) return;
                long id = appointmentRequest.getId();
                List<Appointment> options = byRequest.get(id);
                if (tracker.bestFitness().hardViolations() == 0) {
                    Appointment initial = request.initialSchedule().getAppointments().stream()
                            .filter(a -> a.getRequest().getId() == id).findFirst().orElseThrow();
                    if (options.stream().noneMatch(a -> sameAssignment(a, initial))) {
                        throw new IllegalArgumentException(
                                "Initial assignment for request " + id + " is outside its valid weekly domain");
                    }
                }
                domains.add(options);
            }
        }

        private void search(int index, List<Appointment> assigned) throws InterruptedException {
            if (stopped()) return;

            Schedule partial = new Schedule(assigned);
            // Other evaluators may define a different objective; zero is the safe fallback bound.
            double lowerBound = request.fitnessEvaluator() instanceof DefaultFitnessEvaluator evaluator
                    ? evaluator.waitingCostLowerBound(partial) : 0;
            if (tracker.bestFitness().hardViolations() == 0 && lowerBound >= tracker.bestFitness().softCost()) {
                tracker.completeIteration();
                return;
            }

            if (index == domains.size()) {
                tracker.recordEvaluation(partial, request.fitnessEvaluator().evaluate(request.problem(), partial));
                tracker.completeIteration();
                return;
            }

            // One iteration is one visited search node, including the root and pruned nodes.
            tracker.completeIteration();
            for (Appointment option : domains.get(index)) {
                if (stopped()) return;
                if (conflicts(option, assigned)) continue;
                assigned.add(option);
                search(index + 1, assigned);
                assigned.remove(assigned.size() - 1);
                if (stopReason != null) return;
            }
        }

        private boolean stopped() throws InterruptedException {
            if (stopReason != null) return true;
            stopReason = request.stoppingPolicy().stopReason(tracker.completedIterations(),
                    tracker.lastImprovementIteration(), request.runControl().activeTime()).orElse(null);
            if (stopReason != null) return true;
            if (Thread.currentThread().isInterrupted()) {
                stopReason = StoppingPolicy.StopReason.INTERRUPTED;
            } else if (!request.runControl().checkpoint()) {
                stopReason = StoppingPolicy.StopReason.CANCELLED;
            } else {
                stopReason = request.stoppingPolicy().stopReason(tracker.completedIterations(),
                        tracker.lastImprovementIteration(), request.runControl().activeTime()).orElse(null);
            }
            return stopReason != null;
        }
    }

    private static boolean conflicts(Appointment option, List<Appointment> assigned) {
        for (Appointment other : assigned) {
            if (option.getTimeSlot().overlaps(other.getTimeSlot())
                    && (option.getDoctor().getId() == other.getDoctor().getId()
                    || option.getRoom().getId() == other.getRoom().getId()
                    || option.getRequest().getPatient().getId() == other.getRequest().getPatient().getId())) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameAssignment(Appointment a, Appointment b) {
        return a.getDoctor().getId() == b.getDoctor().getId()
                && a.getRoom().getId() == b.getRoom().getId()
                && a.getTimeSlot().getStart().equals(b.getTimeSlot().getStart())
                && a.getTimeSlot().getEnd().equals(b.getTimeSlot().getEnd());
    }
}
