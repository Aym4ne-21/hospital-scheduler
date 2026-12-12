package com.hospitalscheduler.optimization.branchandbound;

import com.hospitalscheduler.optimization.*;

import java.time.LocalDate;

class BranchAndBoundContractTest extends AbstractOptimizerContractTest {
    @Override
    protected Optimizer createOptimizer() {
        return new BranchAndBoundOptimizer(LocalDate.of(2026, 11, 16));
    }
}
