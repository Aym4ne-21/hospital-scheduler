package com.hospitalscheduler.optimization.simulatedAnnealing;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.AppointmentRequest;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Room;
import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.model.TimeSlot;
import com.hospitalscheduler.optimization.FitnessBreakdown;
import com.hospitalscheduler.optimization.FitnessEvaluator;
import com.hospitalscheduler.optimization.MoveDescriptor;
import com.hospitalscheduler.optimization.OptimizationProblem;
import com.hospitalscheduler.optimization.OptimizationRequest;
import com.hospitalscheduler.optimization.OptimizationResult;
import com.hospitalscheduler.optimization.OptimizationRunTracker;
import com.hospitalscheduler.optimization.OptimizationStatus;
import com.hospitalscheduler.optimization.Optimizer;
import com.hospitalscheduler.optimization.OptimizerRegistry;
import com.hospitalscheduler.optimization.ProgressListener;
import com.hospitalscheduler.optimization.RunControl;
import com.hospitalscheduler.optimization.StoppingPolicy;
import com.hospitalscheduler.optimization.common.EvaluatedSchedule;
import com.hospitalscheduler.repository.ScheduleSnapshot;

import java.time.Duration;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * Recuit Simulé (Simulated Annealing — E18, E19, E20).
 * - Accepte toute amélioration/égalité (delta <= 0) et une détérioration (delta > 0) avec probabilité exp(-delta / T).
 * - Supporte GeometricCooling et LinearCooling (T > 0, borne minimale garantie).
 * - Supporte la calibration automatique de T0 (E20) et le réchauffage optionnel sur stagnation (E20).
 * - Réutilise EvaluatedSchedule (common) et MoveDescriptor.applyTo (scheduler-core) ; préserve lockedRequestIds.
 */
public final class SimulatedAnnealingOptimizer implements Optimizer {

    public static final double DEFAULT_HARD_PENALTY = 10_000.0;
    public static final double DEFAULT_TARGET_ACCEPTANCE = 0.80;
    public static final int DEFAULT_CALIBRATION_SAMPLES = 20;
    public static final int DEFAULT_REHEAT_STAGNATION = 50;
    public static final double DEFAULT_REHEAT_FACTOR = 2.0;
    public static final int DEFAULT_MAX_REHEATS = 3;

    private java.time.LocalDate monday;
    private final CoolingSchedule coolingSchedule;
    private final double hardPenaltyWeight;
    private final boolean autoCalibrateT0;
    private final double targetInitialAcceptance;
    private final int calibrationSamples;
    private final boolean reheatingEnabled;
    private final int reheatStagnationThreshold;
    private final double reheatFactor;
    private final int maxReheats;

    public SimulatedAnnealingOptimizer() {
        this(new GeometricCooling(100.0, 0.95, 0.01), false, false);
    }

    public SimulatedAnnealingOptimizer(CoolingSchedule coolingSchedule) {
        this(coolingSchedule, false, false);
    }

    // [NOTE] Enregistrement prêt pour OptimizerRegistry.implemented() (chaque appel instancie un moteur neuf).
    public static OptimizerRegistry.Registration<OptimizerRegistry.NoConfig> registration() {
        return new OptimizerRegistry.Registration<>(
                new ScheduleSnapshot.Algorithm("sa.v1", "Simulated Annealing", "1"),
                json -> OptimizerRegistry.NoConfig.INSTANCE,
                (monday, cfg) -> new SimulatedAnnealingOptimizer(new GeometricCooling(100.0, 0.95, 0.01), true, false));
    }

    public SimulatedAnnealingOptimizer(
            CoolingSchedule coolingSchedule,
            boolean autoCalibrateT0,
            boolean reheatingEnabled) {
        this(coolingSchedule, DEFAULT_HARD_PENALTY, autoCalibrateT0,
                DEFAULT_TARGET_ACCEPTANCE, DEFAULT_CALIBRATION_SAMPLES,
                reheatingEnabled, DEFAULT_REHEAT_STAGNATION, DEFAULT_REHEAT_FACTOR, DEFAULT_MAX_REHEATS);
    }

    public SimulatedAnnealingOptimizer(
            CoolingSchedule coolingSchedule,
            double hardPenaltyWeight,
            boolean autoCalibrateT0,
            double targetInitialAcceptance,
            int calibrationSamples,
            boolean reheatingEnabled,
            int reheatStagnationThreshold,
            double reheatFactor,
            int maxReheats) {
        this.coolingSchedule = Objects.requireNonNull(coolingSchedule, "CoolingSchedule est obligatoire.");
        if (!Double.isFinite(hardPenaltyWeight) || hardPenaltyWeight <= 0.0) {
            throw new IllegalArgumentException("La pénalité des violations dures doit être strictement positive.");
        }
        if (!Double.isFinite(targetInitialAcceptance) || targetInitialAcceptance <= 0.0 || targetInitialAcceptance >= 1.0) {
            throw new IllegalArgumentException("Le taux d'acceptation cible p0 doit être dans (0, 1).");
        }
        if (calibrationSamples < 0) {
            throw new IllegalArgumentException("Le nombre d'échantillons de calibration ne peut pas être négatif.");
        }
        if (reheatStagnationThreshold <= 0) {
            throw new IllegalArgumentException("Le seuil de stagnation pour réchauffage doit être > 0.");
        }
        if (!Double.isFinite(reheatFactor) || reheatFactor <= 1.0) {
            throw new IllegalArgumentException("Le facteur de réchauffage doit être strictement supérieur à 1.");
        }
        if (maxReheats < 0) {
            throw new IllegalArgumentException("Le nombre maximal de réchauffages ne peut pas être négatif.");
        }
        this.hardPenaltyWeight = hardPenaltyWeight;
        this.autoCalibrateT0 = autoCalibrateT0;
        this.targetInitialAcceptance = targetInitialAcceptance;
        this.calibrationSamples = calibrationSamples;
        this.reheatingEnabled = reheatingEnabled;
        this.reheatStagnationThreshold = reheatStagnationThreshold;
        this.reheatFactor = reheatFactor;
        this.maxReheats = maxReheats;
    }

    @Override
    public String getName() {
        return "Simulated Annealing";
    }

    public CoolingSchedule getCoolingSchedule() {
        return coolingSchedule;
    }

    public boolean isAutoCalibrateT0() {
        return autoCalibrateT0;
    }

    public boolean isReheatingEnabled() {
        return reheatingEnabled;
    }

    // ==================== FORMULES TESTABLES (E18 & E20) ====================

    // [NOTE] Convertit un FitnessBreakdown en énergie scalaire où 1 violation dure pèse plus que le coût souple.
    public static double energy(FitnessBreakdown fitness, double hardPenalty) {
        validateEnergyInput(fitness, hardPenalty);
        BigDecimal exact = new BigDecimal(hardPenalty).multiply(BigDecimal.valueOf(fitness.hardViolations()))
                .add(new BigDecimal(fitness.softCost()));
        double result = exact.doubleValue();
        if (!Double.isFinite(result) || new BigDecimal(result).compareTo(exact) != 0)
            throw new IllegalArgumentException("Scalar energy cannot be represented exactly; use delta instead");
        return result;
    }

    // [NOTE] Calcule Delta = E(voisin) - E(courant). Delta < 0 signifie une amélioration.
    public static double delta(FitnessBreakdown current, FitnessBreakdown candidate, double hardPenalty) {
        validateEnergyInput(current, hardPenalty); validateEnergyInput(candidate, hardPenalty);
        // Subtract before rounding: large H*M must not erase a same-H soft improvement.
        if (current.hardViolations() == candidate.hardViolations()) return candidate.softCost() - current.softCost();
        BigDecimal exact = new BigDecimal(hardPenalty)
                .multiply(BigDecimal.valueOf((long) candidate.hardViolations() - current.hardViolations()))
                .add(new BigDecimal(candidate.softCost())).subtract(new BigDecimal(current.softCost()));
        double result = exact.doubleValue();
        if (!Double.isFinite(result)) return Math.copySign(Double.MAX_VALUE, exact.signum());
        return result == 0 && exact.signum() != 0 ? Math.copySign(Double.MIN_VALUE, exact.signum()) : result;
    }

    private static void validateEnergyInput(FitnessBreakdown fitness, double hardPenalty) {
        Objects.requireNonNull(fitness);
        if (!Double.isFinite(hardPenalty) || hardPenalty <= 0 || fitness.softCost() >= hardPenalty)
            throw new IllegalArgumentException("SA requires finite positive M and every evaluated soft cost strictly below M");
    }

    /** Lexicographic transition cost, not a difference of absolute scalar potentials. */
    static double transitionDelta(FitnessBreakdown current, FitnessBreakdown candidate, double hardPenalty) {
        Objects.requireNonNull(current); Objects.requireNonNull(candidate);
        if (!Double.isFinite(hardPenalty) || hardPenalty <= 0)
            throw new IllegalArgumentException("Hard transition scale must be finite and positive");
        long hardChange = (long) candidate.hardViolations() - current.hardViolations();
        double softChange = candidate.softCost() - current.softCost();
        if (hardChange == 0) return softChange;
        // Both terms are nonnegative: no cancellation or sign reversal is possible.
        double direction = Math.signum(hardChange);
        double magnitude = hardPenalty * Math.abs(hardChange) + Math.max(0, direction * softChange);
        return Math.copySign(Math.min(Double.MAX_VALUE, magnitude), direction);
    }

    // [NOTE] Probabilité de Metropolis : 1.0 si Delta <= 0, sinon exp(-Delta / T).
    public static double acceptanceProbability(double delta, double temperature) {
        if (!Double.isFinite(temperature) || temperature <= 0.0) {
            throw new IllegalArgumentException("La température T doit être strictement positive.");
        }
        if (delta <= 0.0) {
            return 1.0;
        }
        return Math.exp(-delta / temperature);
    }

    // [NOTE] Décide d'accepter ou rejeter un voisin selon la règle de Metropolis.
    public static boolean shouldAccept(double delta, double temperature, Random rng) {
        Objects.requireNonNull(rng);
        if (delta <= 0.0) {
            return true;
        }
        return rng.nextDouble() < acceptanceProbability(delta, temperature);
    }

    // [NOTE] Calibre automatiquement T0 = -moyenne(Delta > 0) / ln(p0), avec repli sûr si aucun Delta positif (E20).
    public static double calibrateInitialTemperature(
            List<Double> sampleDeltas,
            double targetAcceptanceProbability,
            double fallbackTemperature) {
        if (!Double.isFinite(targetAcceptanceProbability)
                || targetAcceptanceProbability <= 0.0
                || targetAcceptanceProbability >= 1.0) {
            throw new IllegalArgumentException("p0 doit être strictement compris entre 0 et 1.");
        }
        if (!Double.isFinite(fallbackTemperature) || fallbackTemperature <= 0.0) {
            throw new IllegalArgumentException("La température de repli doit être strictement positive.");
        }
        if (sampleDeltas == null || sampleDeltas.isEmpty()) {
            return fallbackTemperature;
        }

        double meanPositiveDelta = 0.0;
        int positiveCount = 0;
        for (Double d : sampleDeltas) {
            if (d != null && Double.isFinite(d) && d > 0.0) {
                positiveCount++;
                meanPositiveDelta += (d - meanPositiveDelta) / positiveCount;
            }
        }
        if (positiveCount == 0) {
            return fallbackTemperature;
        }
        double calibrated = -meanPositiveDelta / Math.log(targetAcceptanceProbability);
        return Math.max(1e-3, Math.min(Double.MAX_VALUE, calibrated));
    }

    // [NOTE] Applique un réchauffage multiplicatif borné à maxTemperature (E20).
    public static double applyReheat(double currentTemperature, double factor, double maxTemperature) {
        if (!Double.isFinite(currentTemperature) || currentTemperature <= 0.0) {
            throw new IllegalArgumentException("La température courante doit être strictement positive.");
        }
        if (!Double.isFinite(factor) || factor <= 1.0) {
            throw new IllegalArgumentException("Le facteur de réchauffage doit être > 1.");
        }
        if (!Double.isFinite(maxTemperature) || maxTemperature <= 0.0) {
            throw new IllegalArgumentException("La température maximale doit être > 0.");
        }
        double heated = currentTemperature * factor;
        return Math.min(heated, maxTemperature);
    }

    /** Bind the hospital week explicitly for registry and application callers. */
    public SimulatedAnnealingOptimizer forWeek(java.time.LocalDate monday) {
        com.hospitalscheduler.repository.HospitalWeek.requireMonday(monday);
        var copy = new SimulatedAnnealingOptimizer(coolingSchedule, hardPenaltyWeight, autoCalibrateT0,
                targetInitialAcceptance, calibrationSamples, reheatingEnabled, reheatStagnationThreshold,
                reheatFactor, maxReheats);
        copy.monday = monday;
        return copy;
    }

    @Override
    public OptimizationResult optimize(OptimizationRequest request, ProgressListener listener) {
        Objects.requireNonNull(request);
        Objects.requireNonNull(listener);
        java.time.LocalDate week = monday;
        if (week == null) {
            week = request.initialSchedule().getAppointments().stream()
                    .map(a -> a.getTimeSlot().getStart().toLocalDate())
                    .min(java.util.Comparator.naturalOrder()).orElse(java.time.LocalDate.of(2026, 11, 30))
                    .with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
        }
        var neighborhood = new com.hospitalscheduler.optimization.Neighborhood(week);
        neighborhood.enumerate(request.problem(), request.initialSchedule(), request.lockedRequestIds(), () -> false);
        return new Search(request, listener, neighborhood).run();
    }

    private final class Search {
        private final OptimizationRequest request;
        private final com.hospitalscheduler.optimization.Neighborhood neighborhood;
        private final OptimizationRunTracker tracker;
        private final Random random;
        private EvaluatedSchedule current;
        private StoppingPolicy.StopReason reason;

        private Search(OptimizationRequest request, ProgressListener listener,
                       com.hospitalscheduler.optimization.Neighborhood neighborhood) {
            this.request = request;
            this.neighborhood = neighborhood;
            random = new Random(request.parameters().seed());
            current = new EvaluatedSchedule(request.initialSchedule(),
                    request.fitnessEvaluator().evaluate(request.problem(), request.initialSchedule()));
            tracker = OptimizationRunTracker.start(UUID.randomUUID(), request.runControl(),
                    current.schedule(), current.fitness(), listener);
        }

        private OptimizationResult run() {
            CoolingSchedule cooling = coolingSchedule;
            if (autoCalibrateT0 && checkpoint()) {
                List<Double> deltas = new ArrayList<>();
                for (int i = 0; i < calibrationSamples && checkpoint(); i++) {
                    Optional<MoveDescriptor> move = sampleMove();
                    if (move.isEmpty()) break;
                    EvaluatedSchedule sample = score(move.get());
                    deltas.add(transitionDelta(current.fitness(), sample.fitness(), hardPenaltyWeight));
                }
                double initial = calibrateInitialTemperature(deltas, targetInitialAcceptance, cooling.initialTemperature());
                if (cooling instanceof GeometricCooling geometric) {
                    cooling = new GeometricCooling(initial, geometric.alpha(), Math.min(cooling.minTemperature(), initial));
                } else {
                    cooling = LinearCooling.overSteps(initial, Math.min(cooling.minTemperature(), initial * .01),
                            Math.max(1, request.parameters().maxIterations()));
                }
            }
            double multiplier = 1;
            int lastReheat = 0;
            int reheats = 0;
            while (checkpoint()) {
                Optional<MoveDescriptor> move = sampleMove();
                if (move.isEmpty()) {
                    if (reason == null) reason = StoppingPolicy.StopReason.COMPLETED;
                    break;
                }
                double base = cooling.temperatureAt(tracker.completedIterations());
                double temperature = Math.min(cooling.initialTemperature(),
                        Math.max(cooling.minTemperature(), base * multiplier));
                EvaluatedSchedule candidate = score(move.get());
                if (!checkpoint()) break;
                if (shouldAccept(transitionDelta(current.fitness(), candidate.fitness(), hardPenaltyWeight), temperature, random)) {
                    current = candidate;
                }
                tracker.completeIteration();
                if (reheatingEnabled && reheats < maxReheats
                        && tracker.completedIterations() - Math.max(tracker.lastImprovementIteration(), lastReheat) >= reheatStagnationThreshold) {
                    multiplier = applyReheat(temperature, reheatFactor, cooling.initialTemperature()) / Math.max(1e-12, base);
                    lastReheat = tracker.completedIterations();
                    reheats++;
                }
            }
            return tracker.finish(tracker.bestFitness().hardViolations() == 0
                    ? OptimizationStatus.FEASIBLE : OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND, reason);
        }

        private Optional<MoveDescriptor> sampleMove() {
            var move = neighborhood.sample(request.problem(), current.schedule(), request.lockedRequestIds(),
                    random, 32, this::checkpoint);
            if (move.isEmpty() && checkpoint()) {
                var all = neighborhood.enumerate(request.problem(), current.schedule(), request.lockedRequestIds(), this::checkpoint);
                if (all.hasNext()) return Optional.of(all.next());
            }
            return move;
        }

        private EvaluatedSchedule score(MoveDescriptor move) {
            Schedule candidate = move.applyTo(current.schedule(), request.problem(), request.lockedRequestIds());
            FitnessBreakdown fitness = request.fitnessEvaluator().evaluate(request.problem(), candidate);
            tracker.recordEvaluation(candidate, fitness);
            return new EvaluatedSchedule(candidate, fitness);
        }

        private boolean checkpoint() {
            if (reason != null) return false;
            reason = request.stoppingPolicy().stopReason(tracker.completedIterations(),
                    tracker.lastImprovementIteration(), request.runControl().activeTime()).orElse(null);
            if (reason != null) return false;
            if (Thread.currentThread().isInterrupted()) {
                reason = StoppingPolicy.StopReason.INTERRUPTED;
                return false;
            }
            try {
                if (!request.runControl().checkpoint()) reason = StoppingPolicy.StopReason.CANCELLED;
                else if (Thread.currentThread().isInterrupted()) reason = StoppingPolicy.StopReason.INTERRUPTED;
                else reason = request.stoppingPolicy().stopReason(tracker.completedIterations(),
                        tracker.lastImprovementIteration(), request.runControl().activeTime()).orElse(null);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                reason = StoppingPolicy.StopReason.INTERRUPTED;
            }
            return reason == null;
        }
    }
}
