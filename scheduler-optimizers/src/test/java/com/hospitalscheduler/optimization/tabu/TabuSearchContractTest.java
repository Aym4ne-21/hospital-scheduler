package com.hospitalscheduler.optimization.tabu;

import com.hospitalscheduler.optimization.AbstractOptimizerContractTest;
import com.hospitalscheduler.optimization.Optimizer;
import java.time.LocalDate;

class TabuSearchContractTest extends AbstractOptimizerContractTest {
    @Override
    protected Optimizer createOptimizer() {
        return new TabuSearchOptimizer(LocalDate.of(2026, 11, 16));
    }
}
