package com.hospitalscheduler.service;

import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructor;
import com.hospitalscheduler.repository.HospitalWeek;
import org.junit.jupiter.api.Test;
import java.time.*;
import static org.junit.jupiter.api.Assertions.*;

class RealisticHospitalDatasetTest {
    private static final LocalDate MONDAY=LocalDate.of(2026,12,14);
    @Test void representsVariedReproducibleHospitalData() {
        var week=RealisticHospitalDataset.create(MONDAY);
        assertEquals(week,RealisticHospitalDataset.create(MONDAY));
        assertEquals(4,week.departments().size());assertEquals(12,week.doctors().size());assertEquals(8,week.rooms().size());
        assertEquals(120,week.patients().size());assertEquals(150,week.requests().size());
        assertTrue(week.patients().stream().anyMatch(p->!p.preferences().isEmpty()));
        assertTrue(week.doctors().stream().anyMatch(d->d.specialtyCodes().size()>1));
        assertTrue(week.doctors().stream().anyMatch(d->!d.absences().isEmpty()));
        assertTrue(week.requests().stream().map(HospitalWeek.Request::durationMinutes).distinct().count()>2);
        assertEquals(3,week.requests().stream().map(HospitalWeek.Request::urgency).distinct().count());
        var json=HospitalWeekJsonCodec.toJson(week,new HospitalWeekJsonCodec.DatasetMetadata("test",150,null,"SYNTHETIC_REALISTIC"));
        assertEquals(week,HospitalWeekJsonCodec.fromJson(json).week());
    }
    @Test void greedyConstructsCompleteFeasibleWeekUnderActualConstraints() {
        var data=new HospitalDataService(RealisticHospitalDataset.create(MONDAY));
        var problem=data.getCurrentProblem();
        var evaluator=new DefaultFitnessEvaluator();
        var schedule=new GreedyScheduleConstructor(MONDAY).construct(problem,evaluator);
        assertEquals(150,schedule.getAppointments().size());
        assertTrue(ScheduleCompletenessValidator.isComplete(problem,schedule));
        assertEquals(0,evaluator.evaluate(problem,schedule).hardViolations(),()->evaluator.evaluate(problem,schedule).toString());
    }
}
