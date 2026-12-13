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

    // ==================== BOUCLE D'OPTIMISATION ====================

    // [NOTE] Exécute le Recuit Simulé (calibration T0 optionnelle, refroidissement, réchauffage optionnel, verrous).
    @Override
    public OptimizationResult optimize(OptimizationRequest request, ProgressListener listener) {
        Objects.requireNonNull(request);
        Objects.requireNonNull(listener);

        OptimizationProblem problem = request.problem();
        FitnessEvaluator evaluator = request.fitnessEvaluator();
        StoppingPolicy policy = request.stoppingPolicy();
        RunControl control = request.runControl();
        Set<Long> lockedIds = request.lockedRequestIds();

        EvaluatedSchedule current = new EvaluatedSchedule(
                request.initialSchedule(),
                evaluator.evaluate(problem, request.initialSchedule()));
        OptimizationRunTracker tracker = OptimizationRunTracker.start(
                UUID.randomUUID(), control, current.schedule(), current.fitness(), listener);

        Random random = new Random(request.parameters().seed());
        List<Long> unlockedRequestIds = collectUnlockedRequestIds(current.schedule(), lockedIds);

        // Calibration automatique optionnelle de T0 avant la boucle
        CoolingSchedule activeCooling = coolingSchedule;
        if (autoCalibrateT0 && !unlockedRequestIds.isEmpty() && calibrationSamples > 0
                && request.parameters().maxIterations() > 0) {
            double calibratedT0 = sampleAndCalibrateT0(
                    problem, current, unlockedRequestIds, lockedIds, evaluator, random);
            activeCooling = rebuildCoolingWithInitialT0(coolingSchedule, calibratedT0, request.parameters().maxIterations());
        }

        double maxTemperature = activeCooling.initialTemperature();
        double temperatureMultiplier = 1.0;
        int stagnantIterations = 0;
        int reheatsDone = 0;
        int lastBestImprovementIter = 0;

        StoppingPolicy.StopReason stopReason = null;
        while (stopReason == null) {
            Optional<StoppingPolicy.StopReason> policyStop = policy.stopReason(
                    tracker.completedIterations(),
                    tracker.lastImprovementIteration(),
                    control.activeTime());
            if (policyStop.isPresent()) {
                stopReason = policyStop.get();
                break;
            }

            try {
                if (!control.checkpoint()) {
                    stopReason = StoppingPolicy.StopReason.CANCELLED;
                    break;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                stopReason = StoppingPolicy.StopReason.INTERRUPTED;
                break;
            }

            if (unlockedRequestIds.isEmpty()) {
                stopReason = StoppingPolicy.StopReason.COMPLETED;
                break;
            }

            double baseTemp = activeCooling.temperatureAt(tracker.completedIterations());
            double temperature = Math.min(maxTemperature, Math.max(activeCooling.minTemperature(), baseTemp * temperatureMultiplier));

            MoveDescriptor move = pickRandomMove(problem, current.schedule(), unlockedRequestIds, random);
            Schedule neighborSchedule = move.applyTo(current.schedule(), problem, lockedIds);
            EvaluatedSchedule candidate = new EvaluatedSchedule(
                    neighborSchedule,
                    evaluator.evaluate(problem, neighborSchedule));
            double d = transitionDelta(current.fitness(), candidate.fitness(), hardPenaltyWeight);
            tracker.recordEvaluation(candidate.schedule(), candidate.fitness());
            if (shouldAccept(d, temperature, random)) {
                current = candidate;
            }

            tracker.completeIteration();

            // Suivi stagnation et réchauffage optionnel (E20)
            if (tracker.lastImprovementIteration() > lastBestImprovementIter) {
                lastBestImprovementIter = tracker.lastImprovementIteration();
                stagnantIterations = 0;
            } else {
                stagnantIterations++;
                if (reheatingEnabled && reheatsDone < maxReheats && stagnantIterations >= reheatStagnationThreshold) {
                    double reheated = applyReheat(temperature, reheatFactor, maxTemperature);
                    temperatureMultiplier = reheated / Math.max(1e-12, baseTemp);
                    stagnantIterations = 0;
                    reheatsDone++;
                }
            }
        }

        OptimizationStatus status = (tracker.bestFitness().hardViolations() == 0)
                ? OptimizationStatus.FEASIBLE
                : OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND;
        return tracker.finish(status, stopReason);
    }

    // ==================== CALIBRATION & VOISINAGE ====================

    private double sampleAndCalibrateT0(
            OptimizationProblem problem,
            EvaluatedSchedule initial,
            List<Long> unlockedIds,
            Set<Long> lockedIds,
            FitnessEvaluator evaluator,
            Random random) {
        List<Double> deltas = new ArrayList<>();
        for (int i = 0; i < calibrationSamples; i++) {
            MoveDescriptor move = pickRandomMove(problem, initial.schedule(), unlockedIds, random);
            Schedule sampleSchedule = move.applyTo(initial.schedule(), problem, lockedIds);
            FitnessBreakdown sampleFit = evaluator.evaluate(problem, sampleSchedule);
            deltas.add(transitionDelta(initial.fitness(), sampleFit, hardPenaltyWeight));
        }
        return calibrateInitialTemperature(deltas, targetInitialAcceptance, coolingSchedule.initialTemperature());
    }

    private static CoolingSchedule rebuildCoolingWithInitialT0(
            CoolingSchedule template, double newT0, int maxIterations) {
        double minT = Math.min(template.minTemperature(), newT0 * 0.01);
        if (minT <= 0.0) {
            minT = 1e-4;
        }
        if (template instanceof GeometricCooling) {
            GeometricCooling geo = (GeometricCooling) template;
            return new GeometricCooling(newT0, geo.alpha(), Math.min(minT, newT0));
        }
        if (template instanceof LinearCooling) {
            if (minT < newT0) {
                return LinearCooling.overSteps(newT0, minT, Math.max(1, maxIterations));
            }
            return new LinearCooling(newT0, ((LinearCooling) template).step(), newT0);
        }
        return template;
    }

    private static List<Long> collectUnlockedRequestIds(Schedule schedule, Set<Long> lockedIds) {
        List<Long> ids = new ArrayList<>();
        for (Appointment a : schedule.getAppointments()) {
            long reqId = a.getRequest().getId();
            if (!lockedIds.contains(reqId)) {
                ids.add(reqId);
            }
        }
        return ids;
    }

    private static MoveDescriptor pickRandomMove(
            OptimizationProblem problem,
            Schedule current,
            List<Long> unlockedIds,
            Random random) {

        long reqId = unlockedIds.get(random.nextInt(unlockedIds.size()));
        Appointment target = findAppointmentByRequestId(current, reqId);
        AppointmentRequest req = target.getRequest();

        int moveType = random.nextInt(4);
        if (moveType == 0) {
            LocalDateTime newStart = pickRandomStart(req, target.getDoctor(), target.getTimeSlot().getStart(), random);
            return new MoveDescriptor.MoveAppointment(reqId, newStart);
        } else if (moveType == 1) {
            Doctor newDoc = pickRandomDoctor(req, problem.getDoctors(), target.getDoctor(), random);
            return new MoveDescriptor.ChangeDoctor(reqId, newDoc.getId());
        } else if (moveType == 2) {
            Room newRoom = pickRandomRoom(req, problem.getRooms(), target.getRoom(), random);
            return new MoveDescriptor.ChangeRoom(reqId, newRoom.getId());
        } else if (unlockedIds.size() >= 2) {
            long otherId = reqId;
            while (otherId == reqId) {
                otherId = unlockedIds.get(random.nextInt(unlockedIds.size()));
            }
            return new MoveDescriptor.SwapAppointments(reqId, otherId);
        } else {
            LocalDateTime newStart = pickRandomStart(req, target.getDoctor(), target.getTimeSlot().getStart(), random);
            return new MoveDescriptor.MoveAppointment(reqId, newStart);
        }
    }

    private static Appointment findAppointmentByRequestId(Schedule schedule, long reqId) {
        for (Appointment a : schedule.getAppointments()) {
            if (a.getRequest().getId() == reqId) {
                return a;
            }
        }
        throw new IllegalArgumentException("Demande introuvable dans le planning : " + reqId);
    }

    private static LocalDateTime pickRandomStart(
            AppointmentRequest req, Doctor doctor, LocalDateTime fallbackStart, Random random) {
        int durationMin = Math.max(15, req.getDurationMinutes());
        List<TimeSlot> windows = !req.getAvailableSlots().isEmpty()
                ? req.getAvailableSlots()
                : doctor.getWorkingHours();
        if (windows.isEmpty()) {
            return fallbackStart;
        }
        TimeSlot chosenWindow = windows.get(random.nextInt(windows.size()));
        long windowMinutes = Duration.between(chosenWindow.getStart(), chosenWindow.getEnd()).toMinutes();
        if (windowMinutes < durationMin) {
            return fallbackStart;
        }
        int maxSteps = (int) ((windowMinutes - durationMin) / 15L);
        int stepOffset = (maxSteps > 0) ? random.nextInt(maxSteps + 1) : 0;
        return chosenWindow.getStart().plusMinutes(stepOffset * 15L);
    }

    private static Doctor pickRandomDoctor(
            AppointmentRequest req, List<Doctor> allDoctors, Doctor fallback, Random random) {
        if (allDoctors.isEmpty()) return fallback;
        List<Doctor> matching = new ArrayList<>();
        for (Doctor d : allDoctors) {
            if (req.getSpecialty() != null && req.getSpecialty().equals(d.getSpecialty())) {
                matching.add(d);
            }
        }
        List<Doctor> pool = matching.isEmpty() ? allDoctors : matching;
        return pool.get(random.nextInt(pool.size()));
    }

    private static Room pickRandomRoom(
            AppointmentRequest req, List<Room> allRooms, Room fallback, Random random) {
        if (allRooms.isEmpty()) return fallback;
        List<Room> matching = new ArrayList<>();
        for (Room r : allRooms) {
            if (r.getEquipment().containsAll(req.getRequiredEquipment())) {
                matching.add(r);
            }
        }
        List<Room> pool = matching.isEmpty() ? allRooms : matching;
        return pool.get(random.nextInt(pool.size()));
    }
}
