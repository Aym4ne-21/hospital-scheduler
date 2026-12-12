package com.hospitalscheduler.optimization.simulatedAnnealing;

/**
 * Refroidissement linéaire : T_k = max(minTemperature, T0 - step * k).
 * Exige T0 > 0, step > 0 et 0 < minTemperature <= T0.
 */
public final class LinearCooling implements CoolingSchedule {

    private final double initialTemperature;
    private final double step;
    private final double minTemperature;

    public LinearCooling(double initialTemperature, double step, double minTemperature) {
        if (!Double.isFinite(initialTemperature) || initialTemperature <= 0.0) {
            throw new IllegalArgumentException("La température initiale T0 doit être strictement positive.");
        }
        if (!Double.isFinite(step) || step <= 0.0) {
            throw new IllegalArgumentException("Le pas de refroidissement doit être strictement positif.");
        }
        if (!Double.isFinite(minTemperature) || minTemperature <= 0.0 || minTemperature > initialTemperature) {
            throw new IllegalArgumentException("La température minimale doit être dans (0, T0].");
        }
        this.initialTemperature = initialTemperature;
        this.step = step;
        this.minTemperature = minTemperature;
    }

    // [NOTE] Construit un refroidissement linéaire qui atteint minTemperature en exactement totalSteps étapes.
    public static LinearCooling overSteps(double initialTemperature, double minTemperature, int totalSteps) {
        if (totalSteps <= 0) {
            throw new IllegalArgumentException("Le nombre d'étapes doit être strictement positif.");
        }
        if (!Double.isFinite(initialTemperature) || initialTemperature <= 0.0) {
            throw new IllegalArgumentException("La température initiale T0 doit être strictement positive.");
        }
        if (!Double.isFinite(minTemperature) || minTemperature <= 0.0 || minTemperature >= initialTemperature) {
            throw new IllegalArgumentException("La température minimale doit être strictement dans (0, T0).");
        }
        double computedStep = (initialTemperature - minTemperature) / totalSteps;
        return new LinearCooling(initialTemperature, computedStep, minTemperature);
    }

    @Override
    public String getName() {
        return "LINEAR";
    }

    @Override
    public double initialTemperature() {
        return initialTemperature;
    }

    public double step() {
        return step;
    }

    @Override
    public double minTemperature() {
        return minTemperature;
    }

    // [NOTE] Calcule T_k = T0 - step * k en garantissant T_k >= minTemperature > 0.
    @Override
    public double temperatureAt(int iteration) {
        if (iteration < 0) {
            throw new IllegalArgumentException("L'itération ne peut pas être négative.");
        }
        double raw = initialTemperature - (step * iteration);
        if (raw < minTemperature) {
            return minTemperature;
        }
        return raw;
    }
}
