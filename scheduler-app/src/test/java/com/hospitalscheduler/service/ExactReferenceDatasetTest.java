package com.hospitalscheduler.service;

import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.branchandbound.BranchAndBoundOptimizer;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import com.hospitalscheduler.persistence.CoreModelMapper;
import org.junit.jupiter.api.Test;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ExactReferenceDatasetTest {
    @Test
    void existingDatasetLoaderReadsTheReferenceAndExactSearchCertifies22() throws Exception {
        var dataset = HospitalWeekJsonCodec.readFile(Path.of("../datasets/exact-reference-6.json"));
        var problem = new CoreModelMapper().toProblem(dataset.week());
        assertEquals(6, problem.getRequests().size());
        assertEquals(List.of(3, 3, 2, 2, 1, 1),
                problem.getRequests().stream().map(r -> r.getUrgency()).toList());
        var initial = new GreedyScheduleConstructor(dataset.week().startsOn()).createSeed(problem, List.of());
        var request = new OptimizationRequest(problem, new OptimizationParameters(42, 10000),
                new DefaultFitnessEvaluator(), initial, Set.of(),
                new StoppingPolicy(10000, Optional.empty(), OptionalInt.empty()), new RunControl());
        var result = new BranchAndBoundOptimizer(dataset.week().startsOn()).optimize(request, progress -> {});
        assertEquals(OptimizationStatus.OPTIMAL, result.status());
        assertEquals(new FitnessBreakdown(0, 22), result.bestFitness());
    }
}
