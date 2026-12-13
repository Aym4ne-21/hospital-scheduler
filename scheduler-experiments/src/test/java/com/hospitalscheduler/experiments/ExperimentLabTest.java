package com.hospitalscheduler.experiments;

import com.hospitalscheduler.model.Appointment;
import com.hospitalscheduler.model.AppointmentRequest;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Patient;
import com.hospitalscheduler.model.Room;
import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.model.TimeSlot;
import com.hospitalscheduler.optimization.DefaultFitnessEvaluator;
import com.hospitalscheduler.optimization.OptimizationProblem;
import com.hospitalscheduler.optimization.StoppingPolicy;
import com.hospitalscheduler.optimization.greedy.GreedyOptimizer;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import com.hospitalscheduler.optimization.hillClimbing.HillClimbingOptimizer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExperimentLabTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 16);

    @Test
    void runsMatrixRanksAlgorithmsAndRetainsFailedRuns(@TempDir Path tempDir) throws Exception {
        ExperimentRunner.ExperimentInstance instance = buildSmallInstance("small-3", 0.0);

        List<ExperimentRunner.AlgorithmSpec> algorithms = List.of(
                new ExperimentRunner.AlgorithmSpec(
                        "greedy.v1", "default",
                        monday -> new GreedyOptimizer(new GreedyScheduleConstructor(monday))
                ),
                new ExperimentRunner.AlgorithmSpec(
                        "hc.v1", "first,restarts=1",
                        monday -> new HillClimbingOptimizer(
                                monday, HillClimbingOptimizer.SelectionStrategy.FIRST_IMPROVEMENT, 1)
                ),
                new ExperimentRunner.AlgorithmSpec(
                        "failing.test", "broken",
                        monday -> {
                            throw new IllegalStateException("Simulated failure, with comma");
                        }
                )
        );

        List<Long> seeds = List.of(1001L, 1002L, 1003L);
        StoppingPolicy budget = new StoppingPolicy(10, Optional.empty(), OptionalInt.empty());
        ExperimentRunner runner = new ExperimentRunner();

        List<ExperimentRunner.ExperimentRunRow> rows = runner.runMatrix(
                List.of(instance), algorithms, seeds, new DefaultFitnessEvaluator(), budget
        );

        // 1 instance * 3 algorithms * 3 seeds = 9 rows (including the 3 failed runs)
        assertEquals(9, rows.size());
        long failedCount = rows.stream().filter(r -> !r.succeeded()).count();
        assertEquals(3, failedCount);

        List<ExperimentRunner.AlgorithmSummary> ranked = runner.summarizeAndRank(
                rows, Map.of("small-3", 0.0)
        );
        assertEquals(3, ranked.size());
        assertEquals(1, ranked.get(0).rank());
        assertEquals(1.0, ranked.get(0).feasibilityRate(), 1e-9);
        // Failing algorithm must be ranked last with 0 succeeded runs
        assertEquals("failing.test", ranked.get(2).algorithmId());
        assertEquals(0, ranked.get(2).succeededRuns());

        // Export both CSV files and verify escaping + content
        Path rawCsvPath = tempDir.resolve("raw-runs.csv");
        Path summaryCsvPath = tempDir.resolve("summary.csv");
        CsvExporter.writeRawRuns(rawCsvPath, rows);
        CsvExporter.writeSummaries(summaryCsvPath, ranked);

        String rawCsv = Files.readString(rawCsvPath);
        assertTrue(rawCsv.startsWith("instance,size,algorithm,config,seed,"));
        assertTrue(rawCsv.contains("\"Simulated failure, with comma\""));
        assertEquals(10, rawCsv.lines().count()); // 1 header + 9 rows

        String summaryCsv = Files.readString(summaryCsvPath);
        assertTrue(summaryCsv.startsWith("instance,size,rank,algorithm,config,"));
        assertEquals(4, summaryCsv.lines().count()); // 1 header + 3 algorithms
    }

    @Test
    void gridSearchTunesConfigurationsOnDedicatedInstance() {
        ExperimentRunner.ExperimentInstance tuningInstance = buildSmallInstance("tuning-3", 0.0);

        List<ExperimentRunner.AlgorithmSpec> grid = List.of(
                new ExperimentRunner.AlgorithmSpec(
                        "hc.v1", "first,restarts=0",
                        monday -> new HillClimbingOptimizer(
                                monday, HillClimbingOptimizer.SelectionStrategy.FIRST_IMPROVEMENT, 0)
                ),
                new ExperimentRunner.AlgorithmSpec(
                        "hc.v1", "steepest,restarts=1",
                        monday -> new HillClimbingOptimizer(
                                monday, HillClimbingOptimizer.SelectionStrategy.STEEPEST_DESCENT, 1)
                )
        );

        GridSearchRunner gridSearch = new GridSearchRunner();
        GridSearchRunner.GridSearchResult result = gridSearch.tune(
                tuningInstance,
                grid,
                List.of(1001L, 1002L),
                new DefaultFitnessEvaluator(),
                new StoppingPolicy(8, Optional.empty(), OptionalInt.empty())
        );

        assertEquals(4, result.rawRuns().size());
        assertEquals(2, result.rankedConfigs().size());
        assertEquals(1, result.bestConfig().rank());
        assertFalse(result.bestConfig().configLabel().isBlank());
        assertTrue(result.bestConfig().feasibleRuns() > 0);
    }

    private static ExperimentRunner.ExperimentInstance buildSmallInstance(String name, Double optimum) {
        LocalDateTime start8 = MONDAY.atTime(8, 0);
        TimeSlot shift = new TimeSlot(start8, start8.plusHours(4));

        Doctor doc1 = new Doctor(10L, "Dr. House", "Cardiology", List.of(shift), List.of());
        Doctor doc2 = new Doctor(20L, "Dr. Wilson", "Cardiology", List.of(shift), List.of());
        Room room1 = new Room(100L, "Room 101", Set.of("ECG"));
        Room room2 = new Room(200L, "Room 102", Set.of("ECG"));

        AppointmentRequest req1 = new AppointmentRequest(
                1L, new Patient(1L, "Alice"), "Cardiology", 30, 4, List.of(shift), Set.of("ECG"));
        AppointmentRequest req2 = new AppointmentRequest(
                2L, new Patient(2L, "Bob"), "Cardiology", 30, 2, List.of(shift), Set.of("ECG"));
        AppointmentRequest req3 = new AppointmentRequest(
                3L, new Patient(3L, "Charlie"), "Cardiology", 30, 1, List.of(shift), Set.of("ECG"));

        OptimizationProblem problem = new OptimizationProblem(
                List.of(doc1, doc2), List.of(room1, room2), List.of(req1, req2, req3));

        Schedule initial = new Schedule(List.of(
                new Appointment(req1, doc1, room1, new TimeSlot(start8.plusMinutes(30), start8.plusMinutes(60))),
                new Appointment(req2, doc1, room1, new TimeSlot(start8.plusMinutes(60), start8.plusMinutes(90))),
                new Appointment(req3, doc1, room1, new TimeSlot(start8.plusMinutes(90), start8.plusMinutes(120)))
        ));

        return new ExperimentRunner.ExperimentInstance(name, MONDAY, problem, initial, Set.of(), optimum);
    }
}