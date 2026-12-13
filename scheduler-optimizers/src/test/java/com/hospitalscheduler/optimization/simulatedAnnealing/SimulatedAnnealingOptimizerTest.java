package com.hospitalscheduler.optimization.simulatedAnnealing;

import com.hospitalscheduler.optimization.FitnessBreakdown;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests unitaires J4-YO (E18 & E19) pour le Recuit Simulé :
 * - Calcul de delta (énergie artificielle)
 * - Acceptation pour delta < 0, delta == 0, delta > 0 (exp(-delta / T))
 * - Suites de températures GeometricCooling et LinearCooling + borne finale > 0
 * - Validation des paramètres invalides
 */
class SimulatedAnnealingOptimizerTest {

    @Test
    void deltaAndEnergyRespectHardViolationsOverSoftCost() {
        FitnessBreakdown feasible = new FitnessBreakdown(0, 500.0);
        FitnessBreakdown oneViolation = new FitnessBreakdown(1, 0.0);

        double d = SimulatedAnnealingOptimizer.delta(feasible, oneViolation, 10_000.0);
        assertTrue(d > 0.0, "Passer de 0 à 1 violation dure doit donner un delta positif (détérioration).");
        assertEquals(9_500.0, d, 1e-6);

        double dImprove = SimulatedAnnealingOptimizer.delta(oneViolation, feasible, 10_000.0);
        assertEquals(-9_500.0, dImprove, 1e-6);

        double dZero = SimulatedAnnealingOptimizer.delta(feasible, new FitnessBreakdown(0, 500.0), 10_000.0);
        assertEquals(0.0, dZero, 1e-6);
    }

    @Test
    void acceptanceProbabilityMatchesMetropolisFormula() {
        assertEquals(1.0, SimulatedAnnealingOptimizer.acceptanceProbability(-25.0, 10.0), 1e-12);
        assertEquals(1.0, SimulatedAnnealingOptimizer.acceptanceProbability(0.0, 10.0), 1e-12);

        assertEquals(Math.exp(-5.0 / 10.0), SimulatedAnnealingOptimizer.acceptanceProbability(5.0, 10.0), 1e-12);
        assertEquals(Math.exp(-1.0), SimulatedAnnealingOptimizer.acceptanceProbability(10.0, 10.0), 1e-12);

        double tinyProb = SimulatedAnnealingOptimizer.acceptanceProbability(100.0, 1e-4);
        assertTrue(tinyProb >= 0.0 && tinyProb < 1e-10);

        assertThrows(IllegalArgumentException.class,
                () -> SimulatedAnnealingOptimizer.acceptanceProbability(5.0, 0.0));
        assertThrows(IllegalArgumentException.class,
                () -> SimulatedAnnealingOptimizer.acceptanceProbability(5.0, -1.0));
    }

    @Test
    void shouldAcceptAlwaysAcceptsNonPositiveDeltaAndUsesControlledRandomForPositiveDelta() {
        Random rng = new Random(12345L);
        assertTrue(SimulatedAnnealingOptimizer.shouldAccept(-1.0, 1.0, rng));
        assertTrue(SimulatedAnnealingOptimizer.shouldAccept(0.0, 0.001, rng));

        int acceptedHighT = 0;
        Random rngHigh = new Random(42L);
        for (int i = 0; i < 200; i++) {
            if (SimulatedAnnealingOptimizer.shouldAccept(1.0, 1000.0, rngHigh)) {
                acceptedHighT++;
            }
        }
        assertTrue(acceptedHighT > 190);

        int acceptedLowT = 0;
        Random rngLow = new Random(42L);
        for (int i = 0; i < 200; i++) {
            if (SimulatedAnnealingOptimizer.shouldAccept(10.0, 0.01, rngLow)) {
                acceptedLowT++;
            }
        }
        assertEquals(0, acceptedLowT);
    }

    @Test
    void geometricCoolingProducesExactSequenceAndRespectsLowerBound() {
        GeometricCooling cooling = new GeometricCooling(100.0, 0.5, 1.0);
        assertEquals("GEOMETRIC", cooling.getName());
        assertEquals(100.0, cooling.temperatureAt(0), 1e-9);
        assertEquals(50.0, cooling.temperatureAt(1), 1e-9);
        assertEquals(25.0, cooling.temperatureAt(2), 1e-9);
        assertEquals(12.5, cooling.temperatureAt(3), 1e-9);
        assertEquals(1.0, cooling.temperatureAt(1000), 1e-9);

        assertThrows(IllegalArgumentException.class, () -> new GeometricCooling(0.0, 0.9, 0.01));
        assertThrows(IllegalArgumentException.class, () -> new GeometricCooling(100.0, 1.0, 0.01));
        assertThrows(IllegalArgumentException.class, () -> new GeometricCooling(100.0, 0.0, 0.01));
        assertThrows(IllegalArgumentException.class, () -> new GeometricCooling(100.0, 0.9, 0.0));
        assertThrows(IllegalArgumentException.class, () -> cooling.temperatureAt(-1));
    }

    @Test
    void linearCoolingProducesExactSequenceAndRespectsLowerBound() {
        LinearCooling cooling = new LinearCooling(100.0, 20.0, 5.0);
        assertEquals("LINEAR", cooling.getName());
        assertEquals(100.0, cooling.temperatureAt(0), 1e-9);
        assertEquals(80.0, cooling.temperatureAt(1), 1e-9);
        assertEquals(60.0, cooling.temperatureAt(2), 1e-9);
        assertEquals(20.0, cooling.temperatureAt(4), 1e-9);
        assertEquals(5.0, cooling.temperatureAt(5), 1e-9);
        assertEquals(5.0, cooling.temperatureAt(100), 1e-9);

        LinearCooling over10 = LinearCooling.overSteps(100.0, 10.0, 10);
        assertEquals(100.0, over10.temperatureAt(0), 1e-9);
        assertEquals(55.0, over10.temperatureAt(5), 1e-9);
        assertEquals(10.0, over10.temperatureAt(10), 1e-9);

        assertThrows(IllegalArgumentException.class, () -> new LinearCooling(100.0, 0.0, 1.0));
        assertThrows(IllegalArgumentException.class, () -> new LinearCooling(100.0, 10.0, 0.0));
        assertThrows(IllegalArgumentException.class, () -> LinearCooling.overSteps(100.0, 10.0, 0));
    }

    @Test
    void autoCalibrationComputesKirkpatrickT0AndHandlesNoPositiveDeltas() {
        // Avec deltas positifs [10, 20, 30] (les négatifs/nuls sont ignorés) -> moyenne = 20.0
        List<Double> mixedDeltas = List.of(-5.0, 0.0, 10.0, 20.0, 30.0);
        double p0 = 0.80;
        double t0 = SimulatedAnnealingOptimizer.calibrateInitialTemperature(mixedDeltas, p0, 50.0);
        double expected = -20.0 / Math.log(p0);
        assertEquals(expected, t0, 1e-9);
        // Vérifie qu'à T0, la probabilité d'accepter le delta moyen est bien p0
        assertEquals(p0, SimulatedAnnealingOptimizer.acceptanceProbability(20.0, t0), 1e-9);

        // Aucun delta positif -> retourne la température de repli sûre (> 0)
        assertEquals(50.0,
                SimulatedAnnealingOptimizer.calibrateInitialTemperature(List.of(-10.0, 0.0, -2.5), p0, 50.0), 1e-9);
        assertEquals(50.0,
                SimulatedAnnealingOptimizer.calibrateInitialTemperature(List.of(), p0, 50.0), 1e-9);

        // Paramètres invalides rejetés
        assertThrows(IllegalArgumentException.class,
                () -> SimulatedAnnealingOptimizer.calibrateInitialTemperature(mixedDeltas, 0.0, 50.0));
        assertThrows(IllegalArgumentException.class,
                () -> SimulatedAnnealingOptimizer.calibrateInitialTemperature(mixedDeltas, 1.0, 50.0));
        assertThrows(IllegalArgumentException.class,
                () -> SimulatedAnnealingOptimizer.calibrateInitialTemperature(mixedDeltas, 0.8, 0.0));
    }

    @Test
    void reheatingRaisesTemperatureBoundedByMaxAndOptionOnOffIsRespected() {
        assertEquals(40.0, SimulatedAnnealingOptimizer.applyReheat(20.0, 2.0, 100.0), 1e-9);
        // Plafonné à maxTemperature (ne dépasse jamais T0)
        assertEquals(100.0, SimulatedAnnealingOptimizer.applyReheat(80.0, 2.0, 100.0), 1e-9);

        assertThrows(IllegalArgumentException.class,
                () -> SimulatedAnnealingOptimizer.applyReheat(0.0, 2.0, 100.0));
        assertThrows(IllegalArgumentException.class,
                () -> SimulatedAnnealingOptimizer.applyReheat(20.0, 1.0, 100.0));

        SimulatedAnnealingOptimizer saOff = new SimulatedAnnealingOptimizer(
                new GeometricCooling(100.0, 0.95, 0.01), false, false);
        SimulatedAnnealingOptimizer saOn = new SimulatedAnnealingOptimizer(
                new GeometricCooling(100.0, 0.95, 0.01), true, true);
        assertFalse(saOff.isAutoCalibrateT0());
        assertFalse(saOff.isReheatingEnabled());
        assertTrue(saOn.isAutoCalibrateT0());
        assertTrue(saOn.isReheatingEnabled());
    }
}
