package com.hospitalscheduler.optimization;

import java.util.List;

class BaselineOptimizerContractTest extends AbstractOptimizerContractTest {

    @Override
    protected Optimizer createOptimizer() {
        return new FakeOptimizer(List.of(List.of(sampleInitialSchedule)));
    }
}
