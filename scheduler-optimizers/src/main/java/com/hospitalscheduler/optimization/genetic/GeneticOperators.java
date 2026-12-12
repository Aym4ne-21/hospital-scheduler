package com.hospitalscheduler.optimization.genetic;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.common.EvaluatedSchedule;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.random.RandomGenerator;

/** Genetic operators over Schedule chromosomes, in canonical request-ID order. */
final class GeneticOperators {
    static final Comparator<EvaluatedSchedule> ORDER = (a, b) -> a.fitness().isBetterThan(b.fitness()) ? -1
            : b.fitness().isBetterThan(a.fitness()) ? 1 : 0;
    private GeneticOperators() { }

    /** Prepared once for an unchanged generation; tournament needs no distribution. */
    static final class SelectionPool {
        private final List<EvaluatedSchedule> population;
        private final GeneticConfig config;
        private final List<EvaluatedSchedule> ranked;
        private final double[] cumulative;
        SelectionPool(List<EvaluatedSchedule> population, GeneticConfig config) {
            this.population = List.copyOf(population); this.config = config;
            if (config.selection() == GeneticConfig.Selection.TOURNAMENT) { ranked = List.of(); cumulative = new double[0]; return; }
            ranked = new ArrayList<>(population); ranked.sort(ORDER);
            cumulative = new double[ranked.size()]; double total = 0;
            for (int first = 0; first < ranked.size();) {
                int end = first + 1;
                while (end < ranked.size() && ORDER.compare(ranked.get(first), ranked.get(end)) == 0) end++;
                double weight = ranked.size() - (first + end - 1) / 2.0;
                for (int i = first; i < end; i++) { total += weight; cumulative[i] = total; }
                first = end;
            }
        }
        EvaluatedSchedule select(RandomGenerator random) {
            if (config.selection() == GeneticConfig.Selection.TOURNAMENT) {
                EvaluatedSchedule best = population.get(random.nextInt(population.size()));
                for (int i = 1; i < config.tournamentSize(); i++) {
                    EvaluatedSchedule candidate = population.get(random.nextInt(population.size()));
                    if (ORDER.compare(candidate, best) < 0) best = candidate;
                }
                return best;
            }
            double draw = random.nextDouble() * cumulative[cumulative.length - 1];
            int low = 0, high = cumulative.length - 1;
            while (low < high) {
                int middle = (low + high) >>> 1;
                if (draw < cumulative[middle]) high = middle; else low = middle + 1;
            }
            return ranked.get(low);
        }
    }
    static Schedule crossover(Schedule first, Schedule second, Set<Long> locks, GeneticConfig.Crossover kind,
                              RandomGenerator random, BooleanSupplier checkpoint) {
        List<Appointment> a = ordered(first), b = ordered(second), child = new ArrayList<>();
        int cut = kind == GeneticConfig.Crossover.ONE_POINT ? random.nextInt(a.size() + 1) : 0;
        for (int i = 0; i < a.size(); i++) {
            if (!checkpoint.getAsBoolean()) return first;
            boolean fromFirst = kind == GeneticConfig.Crossover.ONE_POINT ? i < cut : random.nextBoolean();
            child.add(locks.contains(a.get(i).getRequest().getId()) || fromFirst ? a.get(i) : b.get(i));
        }
        return new Schedule(child);
    }
    static Schedule mutate(Schedule schedule, LocalSearchContext context, int attempts) {
        Optional<MoveDescriptor> move = context.neighborhood().sample(context.problem(), schedule,
                context.lockedRequestIds(), context.random(), attempts, context::checkpoint);
        return move.map(m -> m.applyTo(schedule, context.problem(), context.lockedRequestIds())).orElse(schedule);
    }
    static List<EvaluatedSchedule> elites(List<EvaluatedSchedule> population, int count) {
        return population.stream().sorted(ORDER).limit(count).toList();
    }
    static List<Appointment> ordered(Schedule schedule) {
        return schedule.getAppointments().stream().sorted(Comparator.comparingLong(a -> a.getRequest().getId())).toList();
    }
}
