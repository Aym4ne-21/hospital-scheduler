package com.hospitalscheduler.optimization.hillClimbing;

import com.hospitalscheduler.optimization.AbstractOptimizerContractTest;
import com.hospitalscheduler.optimization.Optimizer;

import java.time.LocalDate;

class HillClimbingContractTest extends AbstractOptimizerContractTest {

    @Override
    protected Optimizer createOptimizer() {
        return new HillClimbingOptimizer(
                LocalDate.of(2026, 11, 16),
                HillClimbingOptimizer.SelectionStrategy.FIRST_IMPROVEMENT,
                2
        );
    }
}