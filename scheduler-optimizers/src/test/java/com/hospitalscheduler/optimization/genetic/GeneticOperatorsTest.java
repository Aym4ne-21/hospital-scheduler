package com.hospitalscheduler.optimization.genetic;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.common.EvaluatedSchedule;
import org.junit.jupiter.api.Test;
import java.util.*;
import static com.hospitalscheduler.optimization.genetic.GeneticTestInputs.*;
import static org.junit.jupiter.api.Assertions.*;

class GeneticOperatorsTest {
    private GeneticConfig config(GeneticConfig.Selection selection) {
        return GeneticTestInputs.config(GeneticConfig.Initialization.RANDOM, selection, GeneticConfig.Crossover.UNIFORM, 2, 1, 0, 0, 0);
    }
    private EvaluatedSchedule select(List<EvaluatedSchedule> population, GeneticConfig config, Random random) {
        return new GeneticOperators.SelectionPool(population, config).select(random);
    }
    @Test void tournamentUsesLexicographicMinimization() {
        Schedule s = schedule(problem(), 480, 510);
        var worse = new EvaluatedSchedule(s, new FitnessBreakdown(1, 0));
        var better = new EvaluatedSchedule(s, new FitnessBreakdown(0, 999));
        Random draws = new Random(1) { private int index; @Override public int nextInt(int bound) { return index++ % bound; } };
        assertSame(better, select(List.of(worse, better), config(GeneticConfig.Selection.TOURNAMENT), draws));
    }
    @Test void rouletteTiesHaveEqualWeightsAndBetterRanksHaveHigherWeights() {
        Schedule s = schedule(problem(), 480, 510);
        var a = new EvaluatedSchedule(s, new FitnessBreakdown(0, 0));
        var b = new EvaluatedSchedule(s, new FitnessBreakdown(0, 0));
        assertSame(a, select(List.of(a, b), config(GeneticConfig.Selection.ROULETTE), draw(0.49)));
        assertSame(b, select(List.of(a, b), config(GeneticConfig.Selection.ROULETTE), draw(0.51)));
        var worse = new EvaluatedSchedule(s, new FitnessBreakdown(1, 0));
        assertSame(a, select(List.of(worse, a), config(GeneticConfig.Selection.ROULETTE), draw(0.65)));
        assertSame(worse, select(List.of(worse, a), config(GeneticConfig.Selection.ROULETTE), draw(0.68)));
    }
    private Random draw(double value) { return new Random(1) { @Override public double nextDouble() { return value; } }; }
    @Test void onePointSupportsBothEndpointCutsAndCanonicalIds() {
        OptimizationProblem p = problem(); Schedule a = schedule(p, 480, 510), b = schedule(p, 600, 630);
        for (int cut = 0; cut <= 2; cut++) {
            int fixed = cut;
            Random random = new Random(1) { @Override public int nextInt(int bound) { return fixed; } };
            Schedule child = GeneticOperators.crossover(a, b, Set.of(), GeneticConfig.Crossover.ONE_POINT, random, () -> true);
            assertEquals(List.of(1L, 2L), child.getAppointments().stream().map(x -> x.getRequest().getId()).toList());
            for (int i = 0; i < 2; i++) assertSame(GeneticOperators.ordered(i < cut ? a : b).get(i), child.getAppointments().get(i));
        }
    }
    @Test void uniformCrossoverAndBothOperatorsPreserveLocks() {
        OptimizationProblem p = problem(); Schedule a = schedule(p, 480, 510), b = schedule(p, 600, 630);
        for (GeneticConfig.Crossover kind : GeneticConfig.Crossover.values()) {
            Random random = new Random(1) { @Override public int nextInt(int bound) { return 0; } @Override public boolean nextBoolean() { return false; } };
            Schedule child = GeneticOperators.crossover(a, b, Set.of(1L), kind, random, () -> true);
            assertSame(GeneticOperators.ordered(a).get(0), child.getAppointments().get(0));
            assertSame(GeneticOperators.ordered(b).get(1), child.getAppointments().get(1));
            assertSame(a, GeneticOperators.crossover(a, b, Set.of(), kind, random, () -> false));
        }
    }
    @Test void singleGeneAndEmptyCrossoversStayComplete() {
        var p = problem(); var a = schedule(p, 480, 510).getAppointments().get(0);
        for (GeneticConfig.Crossover kind : GeneticConfig.Crossover.values()) {
            assertEquals(1, GeneticOperators.crossover(new Schedule(List.of(a)), new Schedule(List.of(a)), Set.of(), kind, new Random(1), () -> true).getAppointments().size());
            assertTrue(GeneticOperators.crossover(new Schedule(List.of()), new Schedule(List.of()), Set.of(), kind, new Random(1), () -> true).getAppointments().isEmpty());
        }
    }
    @Test void mutationUsesSharedTimeMovesAndSwaps() {
        for (int type = 0; type <= 1; type++) {
            int fixedType = type;
            Random random = new Random(1) {
                private int call;
                @Override public int nextInt(int bound) { return switch (call++) { case 0 -> 0; case 1 -> fixedType; default -> fixedType == 0 ? 32 : 1; }; }
            };
            var r = request(new DefaultFitnessEvaluator(), 10, Set.of(), new RunControl());
            var h = harness(r, random, 10);
            Schedule mutated = GeneticOperators.mutate(r.initialSchedule(), h.context(), 1);
            Schedule expected = (type == 0 ? new MoveDescriptor.MoveAppointment(1, MONDAY.atTime(8, 0))
                    : new MoveDescriptor.SwapAppointments(1, 2)).applyTo(r.initialSchedule(), r.problem(), Set.of());
            assertEquals(CanonicalScheduleSerializer.serialize(expected), CanonicalScheduleSerializer.serialize(mutated));
        }
    }
    @Test void mutationExcludesLocksAndHandlesNoMutableGenes() {
        var r = request(new DefaultFitnessEvaluator(), 10, Set.of(1L, 2L), new RunControl());
        var h = harness(r, new Random(42), 10);
        assertSame(r.initialSchedule(), GeneticOperators.mutate(r.initialSchedule(), h.context(), 16));
    }
    @Test void elitesAreExactUnmutatedBestIndividuals() {
        var p = problem();
        var a = new EvaluatedSchedule(schedule(p, 480, 510), new FitnessBreakdown(0, 1));
        var b = new EvaluatedSchedule(schedule(p, 600, 630), new FitnessBreakdown(1, 0));
        assertSame(a, GeneticOperators.elites(List.of(b, a), 1).get(0));
        assertTrue(GeneticOperators.elites(List.of(b, a), 0).isEmpty());
    }
    @Test void boundedRepairCanFixCollisionAndRetainsDiagnosticsWhenItCannot() {
        var p = problem(); var bad = schedule(p, 540, 540);
        OptimizationRequest r = new OptimizationRequest(p, new OptimizationParameters(42, 10), new DefaultFitnessEvaluator(), bad,
                Set.of(), new StoppingPolicy(10, Optional.empty(), OptionalInt.empty()), new RunControl());
        Random random = new Random(1) { private int call; @Override public int nextInt(int bound) { return switch (call++ % 3) { case 0 -> 0; case 1 -> 0; default -> 32; }; } };
        var h = harness(r, random, 10);
        var repaired = ScheduleRepair.repair(h.initial(), h.context(), 1, 1);
        assertEquals(0, repaired.fitness().hardViolations()); assertEquals(1, h.context().evaluationCount());
        assertSame(h.initial(), ScheduleRepair.repair(h.initial(), h.context(), 0, 1));
        var locked = new OptimizationRequest(p, r.parameters(), r.fitnessEvaluator(), bad, Set.of(1L, 2L), r.stoppingPolicy(), new RunControl());
        var fixed = harness(locked, new Random(1), 10);
        assertSame(fixed.initial(), ScheduleRepair.repair(fixed.initial(), fixed.context(), 3, 1));
        assertFalse(fixed.initial().fitness().violationDetails().isEmpty());
        assertEquals(0, fixed.context().evaluationCount());
    }
    @Test void unsuccessfulRepairStopsAtAttemptAndEvaluationBudgets() {
        var r = request((p, schedule) -> new FitnessBreakdown(1, 0), 10, Set.of(), new RunControl());
        Random random = new Random(1) { private int call; @Override public int nextInt(int bound) { return switch (call++ % 3) { case 0 -> 0; case 1 -> 0; default -> 32; }; } };
        var h = harness(r, random, 2);
        assertSame(h.initial(), ScheduleRepair.repair(h.initial(), h.context(), 100, 1));
        assertEquals(2, h.context().evaluationCount());
    }

    @Test void uniformCrossoverIndependentlyMixesUnlockedGenes() {
        var p = problem(); var a = schedule(p, 480, 510); var b = schedule(p, 600, 630);
        Random draws = new Random(1) { private boolean first = true; @Override public boolean nextBoolean() { boolean result = first; first = !first; return result; } };
        var child = GeneticOperators.crossover(a, b, Set.of(), GeneticConfig.Crossover.UNIFORM, draws, () -> true);
        assertSame(GeneticOperators.ordered(a).get(0), child.getAppointments().get(0));
        assertSame(GeneticOperators.ordered(b).get(1), child.getAppointments().get(1));
    }
    @Test void preparedRouletteReusesSnapshotAndTreatsSignedZerosAsTies() {
        var p = problem(); var a = new EvaluatedSchedule(schedule(p, 480, 510), new FitnessBreakdown(0, 0.0));
        var b = new EvaluatedSchedule(schedule(p, 540, 570), new FitnessBreakdown(0, -0.0));
        assertEquals(0, GeneticOperators.ORDER.compare(a, b));
        var mutable = new ArrayList<>(List.of(a, b));
        var pool = new GeneticOperators.SelectionPool(mutable, config(GeneticConfig.Selection.ROULETTE));
        mutable.clear();
        for (int i = 0; i < 100; i++) {
            assertSame(a, pool.select(draw(0.49))); assertSame(b, pool.select(draw(0.5)));
        }
        var second = new GeneticOperators.SelectionPool(List.of(a, b), config(GeneticConfig.Selection.ROULETTE));
        Random r1 = new Random(42), r2 = new Random(42);
        for (int i = 0; i < 100; i++) assertSame(pool.select(r1), second.select(r2));
    }
    @Test void repairAttemptLimitIsIndependentOfEvaluationQuota() {
        var r = request((p, schedule) -> new FitnessBreakdown(1, 0), 10, Set.of(), new RunControl());
        Random random = new Random(1) { private int call; @Override public int nextInt(int bound) { return switch (call++ % 3) { case 0 -> 0; case 1 -> 0; default -> 32; }; } };
        var h = harness(r, random, 100);
        assertSame(h.initial(), ScheduleRepair.repair(h.initial(), h.context(), 3, 1));
        assertEquals(3, h.context().evaluationCount()); assertTrue(h.context().checkpoint());
    }

}
