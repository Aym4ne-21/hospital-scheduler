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
            throw new IllegalArgumentException("Initial temperature must be greater than zero.");
        }
        if (!Double.isFinite(step) || step <= 0.0) {
            throw new IllegalArgumentException("Cooling step must be greater than zero.");
        }
        if (!Double.isFinite(minTemperature) || minTemperature <= 0.0 || minTemperature > initialTemperature) {
            throw new IllegalArgumentException("Minimum temperature must be in (0, T0].");
        }
        this.initialTemperature = initialTemperature;
        this.step = step;
        this.minTemperature = minTemperature;
    }

    // [NOTE] Construit un refroidissement linéaire qui atteint minTemperature en exactement totalSteps étapes.
    public static LinearCooling overSteps(double initialTemperature, double minTemperature, int totalSteps) {
        if (totalSteps <= 0) {
            throw new IllegalArgumentException("Step count must be greater than zero.");
        }
        if (!Double.isFinite(initialTemperature) || initialTemperature <= 0.0) {
            throw new IllegalArgumentException("Initial temperature must be greater than zero.");
        }
        if (!Double.isFinite(minTemperature) || minTemperature <= 0.0 || minTemperature >= initialTemperature) {
            throw new IllegalArgumentException("Minimum temperature must be strictly in (0, T0).");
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
            throw new IllegalArgumentException("Iteration cannot be negative.");
        }
        double raw = initialTemperature - (step * iteration);
        if (raw < minTemperature) {
            return minTemperature;
        }
        return raw;
    }
}
