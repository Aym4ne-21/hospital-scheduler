package com.hospitalscheduler.optimization.greedy;

import com.hospitalscheduler.optimization.AbstractOptimizerContractTest;
import com.hospitalscheduler.optimization.Optimizer;

import java.time.LocalDate;

class GreedyOptimizerContractTest extends AbstractOptimizerContractTest {
    @Override
    protected Optimizer createOptimizer() {
        return new GreedyOptimizer(new GreedyScheduleConstructor(LocalDate.of(2026, 11, 16)));
    }
}
