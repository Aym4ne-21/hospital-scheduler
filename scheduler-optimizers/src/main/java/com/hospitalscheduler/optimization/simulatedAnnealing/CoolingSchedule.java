package com.hospitalscheduler.optimization.simulatedAnnealing;

/**
 * Stratégie de refroidissement pour le Recuit Simulé (Simulated Annealing).
 * Calcule une température strictement positive T_k à chaque itération k >= 0.
 */
public interface CoolingSchedule {

    /** Nom court de la stratégie (ex: "GEOMETRIC", "LINEAR"). */
    String getName();

    /** Température initiale T0 (> 0). */
    double initialTemperature();

    /** Borne inférieure de température (> 0) empêchant toute division par zéro. */
    double minTemperature();

    /** Température à l'itération k (k >= 0), toujours >= minTemperature() > 0. */
    double temperatureAt(int iteration);
}
