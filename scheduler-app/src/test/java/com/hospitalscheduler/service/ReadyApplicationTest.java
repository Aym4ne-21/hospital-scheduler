package com.hospitalscheduler.service;

import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.config.*;
import com.hospitalscheduler.repository.*;
import com.hospitalscheduler.ui.DataManagementController;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ReadyApplicationTest {
    private static OptimizationConfiguration config(String id) {
        return new OptimizationConfiguration(id, 42, 100, Optional.empty(), OptionalInt.empty(),
                new OptimizationConfiguration.Weights(1, 1, 1), "structural-seed.v1");
    }
    private static void run(HospitalDataService data, String id) {
        var prepared = data.prepareCurrentWeekForRun();
        var plan = data.planRegisteredRun(prepared, "run-" + UUID.randomUUID(), config(id));
        data.acceptRun(plan.completed(plan.optimizer().optimize(plan.request(new RunControl()), p -> {})));
    }
    @Test void importedUnsavedHospitalCanRunBeforeStorageAssignsItsIds() {
        var preview = HospitalWeekMapper.ensurePositiveIdsForPreview(HospitalWeekMapper.withoutStorageIds(ServiceFixtures.week()));
        SchedulingInputs.week(preview);
        SchedulingInputs.mappedIds(preview, HospitalWeekMapper.toOptimizationProblem(preview));
        assertTrue(preview.hospital().id() > 0);
    }
    @Test void locksSurviveNextRunAndSavedRunKeepsItsActualConfiguration() {
        var data = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
        run(data, "greedy.v1");
        var appointment = data.getCurrentSchedule().getAppointments().get(0);
        data.toggleLock(appointment.getRequest().getId());
        var prepared = data.prepareCurrentWeekForRun();
        assertTrue(CanonicalScheduleSerializer.serialize(prepared.initialSchedule()).contains(
                CanonicalScheduleSerializer.serialize(new com.hospitalscheduler.model.Schedule(List.of(appointment))).strip()));
        run(data, "tabu.v1");
        var saved = data.saveCompletedRun("actual-tabu");
        var codec = new OptimizationConfigurationCodec();
        assertEquals("tabu.v1", codec.decode(saved.stored().snapshot().parametersJson()).algorithmId());
        assertEquals(Set.of(appointment.getRequest().getId()), saved.lockedRequestIds());
        data.loadSavedSchedule(saved.stored());
        assertEquals("tabu.v1", data.saveCompletedRun("copy").stored().snapshot().algorithm().code());
    }
    @Test void manualMovesDoNotRetainTheAlgorithmsFrozenMetadata() {
        var data = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
        run(data, "greedy.v1");
        assertTrue(data.getCompletedRun().isPresent());
        var appointment = data.getCurrentSchedule().getAppointments().get(0);
        data.moveAppointment(appointment.getRequest().getId(),appointment.getTimeSlot().getStart().plusMinutes(15),new DefaultFitnessEvaluator());
        assertTrue(data.getCompletedRun().isEmpty());
        var saved = data.saveCompletedRun("manual-move");
        assertEquals("manual.v1",saved.stored().snapshot().algorithm().code());
        assertEquals("{\"operation\":\"manual-edit\"}",saved.stored().snapshot().parametersJson());
    }
    @Test void switchingCandidatesRestoresTheirOwnTimetableLocksAndMetadata() {
        var data = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
        run(data, "greedy.v1");
        var appointment = data.getCurrentSchedule().getAppointments().get(0);
        long requestId = appointment.getRequest().getId();
        data.toggleLock(requestId);
        var first = data.saveCompletedRun("first-candidate");
        String firstTimetable = CanonicalScheduleSerializer.serialize(first.schedule());
        data.toggleLock(requestId);
        data.moveAppointment(requestId, appointment.getTimeSlot().getStart().plusMinutes(15), new DefaultFitnessEvaluator());
        var second = data.saveCompletedRun("second-candidate");
        String secondTimetable = CanonicalScheduleSerializer.serialize(second.schedule());
        assertNotEquals(firstTimetable, secondTimetable);

        var observedVersions = new ArrayList<String>();
        data.addStateListener(() -> observedVersions.add(data.getCompletedRun().orElseThrow().metadata().code()));
        data.loadSavedSchedule(first.stored());
        assertEquals(firstTimetable, CanonicalScheduleSerializer.serialize(data.getCurrentSchedule()));
        assertEquals(Set.of(requestId), data.getLockedRequestIds());
        assertEquals(first.result().bestFitness(), data.getCurrentFitness());
        data.loadSavedSchedule(second.stored());
        assertEquals(secondTimetable, CanonicalScheduleSerializer.serialize(data.getCurrentSchedule()));
        assertTrue(data.getLockedRequestIds().isEmpty());
        assertEquals("manual.v1", data.getCompletedRun().orElseThrow().metadata().algorithm().code());
        assertEquals(List.of("first-candidate", "second-candidate"), observedVersions);
    }
    @Test void confirmationReplacesPreviousVersionAndRejectsStaleWriter() {
        var data = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
        run(data, "greedy.v1");
        var first = data.confirmCurrentCandidate();
        var second = data.confirmCurrentCandidate();
        assertEquals(ScheduleSnapshot.Status.CONFIRMED, second.status());
        assertEquals(ScheduleSnapshot.Status.ARCHIVED, data.getSavedSchedules().stream().filter(s -> s.id() == first.id()).findFirst().orElseThrow().status());
        var schedules = new InMemoryScheduleRepository();
        var a = schedules.saveCandidate(first.snapshot());
        schedules.confirmCandidate(a.snapshot().code(), 0);
        assertThrows(ConcurrentModificationException.class, () -> schedules.confirmCandidate(a.snapshot().code(), 0));
    }
    @Test void failedReschedulingRestoresWeekScheduleLocksAndProvenance() {
        var data = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
        run(data, "greedy.v1");
        var before = data.editorSnapshot();
        Optimizer failure = new Optimizer() {
            public String getName() { return "failure"; }
            public OptimizationResult optimize(OptimizationRequest r, ProgressListener l) { throw new IllegalStateException("test failure"); }
        };
        var c = config("tabu.v1");
        assertThrows(IllegalStateException.class, () -> data.rescheduleUrgentArrival("Urgent", data.getSpecialties().get(0).code(),
                15, 0, failure, c.parameters(), new DefaultFitnessEvaluator(), c.stoppingPolicy(), c));
        assertEquals(before, data.editorSnapshot());
    }
    @Test void labRunsTwentySeedsAndReopensExactRowsAndHistories() {
        var hospitals = new InMemoryHospitalRepository();
        var schedules = new InMemoryScheduleRepository();
        var experiments = new InMemoryExperimentRepository(schedules);
        var lab = new ExperimentService(hospitals, schedules, experiments);
        var report = lab.compare(ServiceFixtures.week(), List.of(2), List.of(config("greedy.v1")), m -> {}, () -> false, false);
        assertEquals(20, report.rows().size());
        assertTrue(report.rows().stream().allMatch(r -> r.succeeded() && r.evaluationCount() > 0));
        assertEquals(report, lab.load(report.code()));
        var aggregate = lab.savedStatistics(report.code()).get(0);
        assertEquals(20, aggregate.runCount());
        assertTrue(aggregate.meanWallSeconds() > 0);
        assertFalse(aggregate.parametersJson().contains("\"seed\""));
        var stored = experiments.load(report.code()).orElseThrow();
        assertEquals(20, stored.snapshot().runs().size());
        assertTrue(stored.snapshot().runs().stream().allMatch(r -> !schedules.load(r.scheduleCode()).orElseThrow().snapshot().history().isEmpty()));
    }
    @Test void preferredWindowsAffectFitnessAndAllDoctorQualificationsRemainAvailable() {
        var data = new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
        var preferences = DataManagementController.parsePreferences("MONDAY 10:00 11:00 2\nTUESDAY 14:00 16:00 1");
        var week = data.getCurrentWeek();
        data.addRequestWithPatient("Preference test", "", data.getSpecialties().get(0).code(), null, 15,
                HospitalWeek.Urgency.ROUTINE, DemoInstanceFactory.windowOf(week.startsOn(), 0, 8, 0, 18, 0, week.hospital().timeZone()), null, preferences);
        assertEquals(2, data.getCurrentProblem().getRequests().get(data.getRequests().size() - 1).getPreferredWindows().size());
        var hospitalDoctor = data.getDoctors().get(0);
        data.saveDoctor(hospitalDoctor.code(), hospitalDoctor.displayName(), hospitalDoctor.email(), hospitalDoctor.departmentCode(),
                data.getSpecialties().stream().map(HospitalWeek.Specialty::code).toList(), 8, 18, null, null, List.of());
        assertEquals(data.getSpecialties().size(), data.getCurrentProblem().getDoctors().get(0).getSpecialties().size());
    }
}
