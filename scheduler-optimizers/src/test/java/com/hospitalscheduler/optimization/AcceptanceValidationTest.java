package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.AppointmentRequest;
import com.hospitalscheduler.model.Doctor;
import com.hospitalscheduler.model.Patient;
import com.hospitalscheduler.model.Room;
import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.model.TimeSlot;
import com.hospitalscheduler.optimization.genetic.GeneticConfig;
import com.hospitalscheduler.optimization.genetic.GeneticOptimizer;
import com.hospitalscheduler.optimization.greedy.GreedyOptimizer;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import com.hospitalscheduler.optimization.hillClimbing.HillClimbingLocalImprover;
import com.hospitalscheduler.optimization.hillClimbing.HillClimbingOptimizer;
import com.hospitalscheduler.optimization.tabu.TabuSearchOptimizer;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AcceptanceValidationTest {

    @Test
    void metaheuristicsReachCertifiedSixRequestOptimum() {
        OptimizationProblem problem = SixRequestReference.problem();
        Schedule initial = SixRequestReference.initialSchedule(problem);
        DefaultFitnessEvaluator evaluator = new DefaultFitnessEvaluator();
        LocalDate monday = SixRequestReference.MONDAY;

        // Sanity check: reversed urgency starting point has score (0, 38)
        assertEquals(new FitnessBreakdown(0, 38.0), evaluator.evaluate(problem, initial));

        Map<String, Optimizer> metaheuristics = new LinkedHashMap<>();
        metaheuristics.put("Hill Climbing (Steepest)", new HillClimbingOptimizer(
                monday, HillClimbingOptimizer.SelectionStrategy.STEEPEST_DESCENT, 1));
        metaheuristics.put("Tabu Search", new TabuSearchOptimizer(monday));
        metaheuristics.put("Genetic Algorithm", new GeneticOptimizer(
                monday, GeneticConfig.defaults(), null));
        metaheuristics.put("Memetic (GA + HC)", new GeneticOptimizer(
                monday, GeneticConfig.defaults(), new HillClimbingLocalImprover()));

        metaheuristics.put("Simulated Annealing", new com.hospitalscheduler.optimization.simulatedAnnealing.SimulatedAnnealingOptimizer().forWeek(monday));
        int maxIterations = 25;
        for (Map.Entry<String, Optimizer> entry : metaheuristics.entrySet()) {
            int budget = entry.getKey().equals("Simulated Annealing") ? 3000 : maxIterations;
            OptimizationRequest request = new OptimizationRequest(
                    problem,
                    new OptimizationParameters(42L, budget),
                    evaluator,
                    initial,
                    Set.of(),
                    new StoppingPolicy(budget, Optional.empty(), OptionalInt.empty()),
                    new RunControl()
            );

            OptimizationResult result = entry.getValue().optimize(request, progress -> { });

            assertTrue(
                    ScheduleCompletenessValidator.isComplete(problem, result.bestSchedule()),
                    entry.getKey() + " must return a complete 6-request schedule"
            );
            assertEquals(
                    SixRequestReference.OPTIMUM.hardViolations(),
                    result.bestFitness().hardViolations(),
                    entry.getKey() + " must achieve 0 hard violations on SixRequestReference"
            );
            assertEquals(
                    SixRequestReference.OPTIMUM.softCost(),
                    result.bestFitness().softCost(),
                    1e-6,
                    entry.getKey() + " must reach the certified optimum (0, 22) within " + maxIterations + " iterations"
            );
        }
    }

    @Test
    void nonExactEnginesProduceZeroHardViolationsOn150RequestWeek() {
        LocalDate monday = LocalDate.of(2026, 11, 16);
        OptimizationProblem problem = buildFeasible150RequestProblem(monday);
        DefaultFitnessEvaluator evaluator = new DefaultFitnessEvaluator();

        // Build a complete greedy initial schedule (exact search is scoped to <= 15 requests)
        GreedyScheduleConstructor constructor = new GreedyScheduleConstructor(monday);
        Schedule initialSeed = constructor.createSeed(problem, List.of());

        OptimizationRequest greedyRequest = new OptimizationRequest(
                problem,
                new OptimizationParameters(42L, 200),
                evaluator,
                initialSeed,
                Set.of(),
                new StoppingPolicy(200, Optional.of(Duration.ofSeconds(5)), OptionalInt.empty()),
                new RunControl()
        );
        OptimizationResult greedyResult = new GreedyOptimizer(constructor).optimize(greedyRequest, p -> { });
        assertEquals(150, greedyResult.bestSchedule().getAppointments().size());
        assertTrue(ScheduleCompletenessValidator.isComplete(problem, greedyResult.bestSchedule()));
        assertEquals(0, greedyResult.bestFitness().hardViolations());

        Schedule greedyStart = greedyResult.bestSchedule();

        Map<String, Optimizer> nonExactMetaheuristics = new LinkedHashMap<>();
        nonExactMetaheuristics.put("Hill Climbing (First)", new HillClimbingOptimizer(
                monday, HillClimbingOptimizer.SelectionStrategy.FIRST_IMPROVEMENT, 0));
        nonExactMetaheuristics.put("Tabu Search", new TabuSearchOptimizer(monday));
        nonExactMetaheuristics.put("Genetic Algorithm", new GeneticOptimizer(
                monday, GeneticConfig.defaults(), null));
        nonExactMetaheuristics.put("Memetic (GA + HC)", new GeneticOptimizer(
                monday, GeneticConfig.defaults(), new HillClimbingLocalImprover()));

        nonExactMetaheuristics.put("Simulated Annealing", new com.hospitalscheduler.optimization.simulatedAnnealing.SimulatedAnnealingOptimizer().forWeek(monday));
        for (Map.Entry<String, Optimizer> entry : nonExactMetaheuristics.entrySet()) {
            OptimizationRequest request = new OptimizationRequest(
                    problem,
                    new OptimizationParameters(42L, 5),
                    evaluator,
                    greedyStart,
                    Set.of(),
                    new StoppingPolicy(5, Optional.of(Duration.ofSeconds(2)), OptionalInt.empty()),
                    new RunControl()
            );

            OptimizationResult result = entry.getValue().optimize(request, p -> { });

            assertEquals(
                    150,
                    result.bestSchedule().getAppointments().size(),
                    entry.getKey() + " must return 150 bookings"
            );
            assertTrue(
                    ScheduleCompletenessValidator.isComplete(problem, result.bestSchedule()),
                    entry.getKey() + " must schedule every one of the 150 requests uniquely"
            );
            assertEquals(
                    0,
                    result.bestFitness().hardViolations(),
                    entry.getKey() + " must have 0 hard violations on the 150-request instance"
            );
        }
    }

    private static OptimizationProblem buildFeasible150RequestProblem(LocalDate monday) {
        List<TimeSlot> weekShifts = new ArrayList<>();
        for (int day = 0; day < 5; day++) {
            LocalDate date = monday.plusDays(day);
            weekShifts.add(new TimeSlot(date.atTime(8, 0), date.atTime(16, 0)));
        }

        List<Doctor> doctors = List.of(
                new Doctor(1L, "Dr. Cardio 1", "CARDIOLOGY", weekShifts, List.of()),
                new Doctor(2L, "Dr. Cardio 2", "CARDIOLOGY", weekShifts, List.of()),
                new Doctor(3L, "Dr. Cardio 3", "CARDIOLOGY", weekShifts, List.of()),
                new Doctor(4L, "Dr. Derma 1", "DERMATOLOGY", weekShifts, List.of()),
                new Doctor(5L, "Dr. Derma 2", "DERMATOLOGY", weekShifts, List.of())
        );

        List<Room> rooms = List.of(
                new Room(1L, "Room 101", Set.of("ECG")),
                new Room(2L, "Room 102", Set.of("ECG")),
                new Room(3L, "Room 103", Set.of("ECG")),
                new Room(4L, "Room 104", Set.of()),
                new Room(5L, "Room 105", Set.of())
        );

        List<AppointmentRequest> requests = new ArrayList<>(150);
        for (int i = 0; i < 150; i++) {
            long id = i + 1L;
            boolean cardiology = (i % 5) < 3;
            String specialty = cardiology ? "CARDIOLOGY" : "DERMATOLOGY";
            Set<String> equipment = cardiology ? Set.of("ECG") : Set.of();
            int urgency = (i % 5) + 1;
            requests.add(new AppointmentRequest(
                    id,
                    new Patient(id, "Patient " + id),
                    specialty,
                    30,
                    urgency,
                    weekShifts,
                    equipment
            ));
        }

        return new OptimizationProblem(doctors, rooms, requests);
    }
}