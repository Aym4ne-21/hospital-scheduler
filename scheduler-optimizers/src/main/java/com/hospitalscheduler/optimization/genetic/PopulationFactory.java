package com.hospitalscheduler.optimization.genetic;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.common.EvaluatedSchedule;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import java.time.LocalDate;
import java.util.*;

/** Initial best occupies one slot in every mode; all other members use the requested policy. */
final class PopulationFactory {
    private PopulationFactory() { }
    static List<EvaluatedSchedule> create(EvaluatedSchedule baseline, GeneticConfig config, LocalDate monday,
                                         LocalSearchContext context, FitnessEvaluator evaluator, OptimizationRunTracker tracker) {
        List<EvaluatedSchedule> population = new ArrayList<>(); population.add(baseline);
        EvaluatedSchedule greedy = null;
        for (int i = 1; i < config.populationSize() && context.checkpoint(); i++) {
            boolean useGreedy = config.initialization() == GeneticConfig.Initialization.GREEDY
                    || config.initialization() == GeneticConfig.Initialization.MIXED && i % 2 == 1;
            Schedule candidate;
            if (useGreedy) {
                if (greedy == null) {
                    var constructor = new GreedyScheduleConstructor(monday);
                    var callbacks = new GreedyScheduleConstructor.Callbacks() {
                        private EvaluatedSchedule current = baseline;
                        @Override public boolean checkpoint() { return context.checkpoint(); }
                        @Override public void evaluated(Schedule schedule, FitnessBreakdown fitness) { tracker.recordEvaluation(schedule, fitness); }
                        @Override public void selected(Schedule schedule, FitnessBreakdown fitness) { current = new EvaluatedSchedule(schedule, fitness); }
                    };
                    constructor.construct(context.problem(), evaluator, baseline.schedule(), context.lockedRequestIds(), callbacks);
                    greedy = callbacks.current;
                    population.add(greedy);
                    continue;
                }
                candidate = GeneticOperators.mutate(greedy.schedule(), context, config.samplingAttempts());
                var varied = candidate == greedy.schedule() ? Optional.of(greedy) : context.evaluate(candidate);
                if (varied.isEmpty()) break;
                population.add(varied.get());
                continue;
            }
            candidate = random(baseline.schedule(), monday, context);
            var evaluated = context.evaluate(candidate);
            if (evaluated.isEmpty()) break;
            population.add(ScheduleRepair.repair(evaluated.get(), context, config.repairAttempts(), config.samplingAttempts()));
        }
        return population;
    }
    static Schedule random(Schedule baseline, LocalDate monday, LocalSearchContext context) {
        List<Doctor> doctors = context.problem().getDoctors().stream().sorted(Comparator.comparingLong(Doctor::getId)).toList();
        List<Room> rooms = context.problem().getRooms().stream().sorted(Comparator.comparingLong(Room::getId)).toList();
        List<Appointment> result = new ArrayList<>();
        for (Appointment original : GeneticOperators.ordered(baseline)) {
            if (!context.checkpoint()) return baseline;
            if (context.lockedRequestIds().contains(original.getRequest().getId())) { result.add(original); continue; }
            var request = original.getRequest();
            var start = monday.atStartOfDay().plusMinutes(15L * context.random().nextInt(673 - request.getDurationMinutes() / 15));
            result.add(new Appointment(request, doctors.get(context.random().nextInt(doctors.size())),
                    rooms.get(context.random().nextInt(rooms.size())), new TimeSlot(start, start.plusMinutes(request.getDurationMinutes()))));
        }
        return new Schedule(result);
    }
}
