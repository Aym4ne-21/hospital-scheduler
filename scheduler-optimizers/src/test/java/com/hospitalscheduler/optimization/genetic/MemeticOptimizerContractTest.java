package com.hospitalscheduler.optimization.genetic;

import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.hillClimbing.HillClimbingLocalImprover;
import java.time.LocalDate;

class MemeticOptimizerContractTest extends AbstractOptimizerContractTest {
    @Override protected Optimizer createOptimizer() {
        return new GeneticOptimizer(LocalDate.of(2026, 11, 16), GeneticConfig.defaults(), new HillClimbingLocalImprover());
    }
}
