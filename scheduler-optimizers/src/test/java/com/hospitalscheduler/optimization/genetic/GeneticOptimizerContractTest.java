package com.hospitalscheduler.optimization.genetic;

import com.hospitalscheduler.optimization.*;
import java.time.LocalDate;

class GeneticOptimizerContractTest extends AbstractOptimizerContractTest {
    @Override protected Optimizer createOptimizer() { return new GeneticOptimizer(LocalDate.of(2026, 11, 16)); }
}
