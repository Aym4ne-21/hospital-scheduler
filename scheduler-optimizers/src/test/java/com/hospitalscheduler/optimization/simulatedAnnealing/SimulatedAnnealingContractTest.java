package com.hospitalscheduler.optimization.simulatedAnnealing;

import com.hospitalscheduler.optimization.AbstractOptimizerContractTest;
import com.hospitalscheduler.optimization.Optimizer;

/**
 * Exécute automatiquement les 6 tests du contrat partagé AbstractOptimizerContractTest
 * (reproductibilité, verrous, budget nul, annulation, politique d'arrêt, historique)
 * sur SimulatedAnnealingOptimizer.
 */
class SimulatedAnnealingContractTest extends AbstractOptimizerContractTest {
    @Override
    protected Optimizer createOptimizer() {
        return new SimulatedAnnealingOptimizer(new GeometricCooling(100.0, 0.95, 0.01));
    }
}
