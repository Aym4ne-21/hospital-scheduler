package com.hospitalscheduler.optimization.simulatedAnnealing;

/**
 * Refroidissement géométrique : T_k = max(minTemperature, T0 * alpha^k).
 * Exige T0 > 0, 0 < alpha < 1 et 0 < minTemperature <= T0.
 */
public final class GeometricCooling implements CoolingSchedule {

    private final double initialTemperature;
    private final double alpha;
    private final double minTemperature;

    public GeometricCooling(double initialTemperature, double alpha) {
        this(initialTemperature, alpha, Math.min(1e-3, initialTemperature));
    }

    public GeometricCooling(double initialTemperature, double alpha, double minTemperature) {
        if (!Double.isFinite(initialTemperature) || initialTemperature <= 0.0) {
            throw new IllegalArgumentException("Initial temperature must be greater than zero.");
        }
        if (!Double.isFinite(alpha) || alpha <= 0.0 || alpha >= 1.0) {
            throw new IllegalArgumentException("Cooling rate must be strictly between 0 and 1.");
        }
        if (!Double.isFinite(minTemperature) || minTemperature <= 0.0 || minTemperature > initialTemperature) {
            throw new IllegalArgumentException("Minimum temperature must be in (0, T0].");
        }
        this.initialTemperature = initialTemperature;
        this.alpha = alpha;
        this.minTemperature = minTemperature;
    }

    @Override
    public String getName() {
        return "GEOMETRIC";
    }

    @Override
    public double initialTemperature() {
        return initialTemperature;
    }

    public double alpha() {
        return alpha;
    }

    @Override
    public double minTemperature() {
        return minTemperature;
    }

    // [NOTE] Calcule T_k = T0 * alpha^k en garantissant T_k >= minTemperature > 0.
    @Override
    public double temperatureAt(int iteration) {
        if (iteration < 0) {
            throw new IllegalArgumentException("Iteration cannot be negative.");
        }
        double raw = initialTemperature * Math.pow(alpha, iteration);
        if (raw < minTemperature) {
            return minTemperature;
        }
        return raw;
    }
}
