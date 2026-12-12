package com.hospitalscheduler.persistence;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.repository.*;
import com.hospitalscheduler.repository.ExperimentSnapshot.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ExperimentRepositoryJdbcIT extends PostgresIntegrationTest {
    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 30);
    private static final ScheduleSnapshot.Algorithm ALGORITHM = new ScheduleSnapshot.Algorithm("test.v1", "Test", "1");
    private ExperimentRepositoryJdbc experiments;
    private ScheduleRepositoryJdbc schedules;

    @BeforeEach
    void seedHospital() throws Exception {
        experiments = new ExperimentRepositoryJdbc(dataSource);
        schedules = new ScheduleRepositoryJdbc(dataSource);
        try (var c = dataSource.getConnection(); var s = c.createStatement()) {
            s.executeUpdate("""
                    INSERT INTO hospital.hospital(code,name,time_zone) VALUES ('reference.hospital','Reference','UTC');
                    INSERT INTO hospital.department(code,hospital_id,name) VALUES ('dept',1,'Test');
                    INSERT INTO hospital.specialty(code,department_id,name) VALUES ('CARDIOLOGY',1,'Test');
                    INSERT INTO hospital.doctor(code,department_id,display_name) VALUES ('doctor',1,'Doctor');
                    INSERT INTO hospital.room_type(code,name) VALUES ('type','Test');
                    INSERT INTO hospital.room(code,department_id,room_type_id,name) VALUES ('room',1,1,'Room');
                    INSERT INTO hospital.patient(code,display_name) VALUES ('patient1','One'),('patient2','Two');
                    INSERT INTO hospital.appointment_request(code,patient_id,specialty_id,duration_minutes,urgency,requested_at)
                    VALUES ('request1',1,1,15,'URGENT',current_timestamp),('request2',2,1,15,'ROUTINE',current_timestamp);
                    """);
        }
    }

    @Test
    void roundTripsTwentySeedsAndReusesSavedHistoriesForPastCurves() {
        List<Run> runs = new ArrayList<>();
        for (int seed = 1; seed <= 20; seed++) {
            saveRun("run." + seed, seed, seed, seed == 20 ? 1 : 0, 5);
            runs.add(new Run("two", "run." + seed));
        }
        Stored saved = experiments.save(snapshot("comparison", instance(), runs));
        ExperimentRepository reopened = new ExperimentRepositoryJdbc(dataSource);
        assertEquals(saved, reopened.load("comparison").orElseThrow());
        assertEquals(20, saved.snapshot().runs().size());
        var curve = new ScheduleRepositoryJdbc(dataSource).loadResult("run.1", problem()).orElseThrow();
        assertEquals(List.of(new FitnessBreakdown(2, 40), new FitnessBreakdown(0, 1)), curve.result().history());
        assertEquals(Set.of(1L), curve.lockedRequestIds());
        assertEquals(1, curve.stored().snapshot().randomSeed());
        assertTrue(saved.snapshot().instances().get(0).datasetJson().contains("schemaVersion"));
        Summary stats = reopened.summarize("comparison").get(0);
        assertEquals(20, stats.runCount());
        assertEquals(19, stats.feasibleCount());
        assertEquals(new FitnessBreakdown(0, 1), stats.bestFitness());
        assertEquals(0.05, stats.meanHardViolations(), 1e-10);
        assertEquals(10.5, stats.meanSoftCost(), 1e-10);
        assertEquals(Math.sqrt(35), stats.sampleStddevSoftCost().orElseThrow(), 1e-10);
        assertEquals(10.5, stats.meanWallSeconds(), 1e-10);
        assertFalse(stats.parametersJson().contains("seed"));
    }

    @Test
    void separatesDifferentSettingsAndLeavesSingleRunDeviationUndefined() {
        saveRun("first", 1, 7, 0, 5);
        saveRun("second", 2, 3, 0, 6);
        experiments.save(snapshot("settings", instance(), List.of(new Run("two", "first"), new Run("two", "second"))));
        var summaries = experiments.summarize("settings");
        assertEquals(2, summaries.size());
        assertTrue(summaries.stream().allMatch(s -> s.runCount() == 1 && s.sampleStddevSoftCost().isEmpty()));
    }

    @Test
    void aMissingRunRollsBackBothTheExperimentAndItsInstanceBatch() throws Exception {
        saveRun("valid", 1, 1, 0, 5);
        assertThrows(IllegalArgumentException.class, () -> experiments.save(snapshot("bad", instance(),
                List.of(new Run("two", "valid"), new Run("two", "missing")))));
        assertEquals(0, count("experiment"));
        assertEquals(0, count("experiment_instance"));
        assertEquals(0, count("experiment_run"));
        assertEquals(1, count("schedule"));
    }

    @Test
    void rejectsHospitalWeekAndSizeMismatchesWithoutPartialWrites() throws Exception {
        saveRun("valid", 1, 1, 0, 5);
        for (Instance instance : List.of(
                new Instance("two", "missing", MONDAY, 2, "{}"),
                new Instance("two", "reference.hospital", MONDAY.plusWeeks(1), 2, "{}"),
                new Instance("two", "reference.hospital", MONDAY, 3, "{}"))) {
            assertThrows(IllegalArgumentException.class,
                    () -> experiments.save(snapshot("bad", instance, List.of(new Run("two", "valid")))));
            assertEquals(0, count("experiment"));
        }
    }

    @Test
    void duplicateCodeCannotOverwriteAPreviousExperiment() {
        Stored saved = experiments.save(snapshot("immutable", instance(), List.of()));
        var error = assertThrows(ExperimentRepositoryException.class,
                () -> experiments.save(snapshot("immutable", instance(), List.of())));
        assertEquals("23505", ((SQLException) error.getCause()).getSQLState());
        assertEquals(saved, experiments.load("immutable").orElseThrow());
    }

    @Test
    void rejectsNonObjectJsonAndKeepsUnknownExperimentsEmpty() {
        assertThrows(ExperimentRepositoryException.class, () -> experiments.save(new ExperimentSnapshot(
                "bad", "Bad", "[]", List.of(instance()), List.of())));
        assertThrows(ExperimentRepositoryException.class, () -> experiments.save(snapshot("bad",
                new Instance("two", "reference.hospital", MONDAY, 2, "[]"), List.of())));
        assertTrue(experiments.load("missing").isEmpty());
        assertTrue(experiments.summarize("missing").isEmpty());
    }

    private void saveRun(String code, int seed, double cost, int violations, int tenure) {
        var problem = problem();
        List<Appointment> appointments = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            var start = MONDAY.atTime(9, 0).plusMinutes(i * 15L);
            appointments.add(new Appointment(problem.getRequests().get(i), problem.getDoctors().get(0),
                    problem.getRooms().get(0), new TimeSlot(start, start.plusMinutes(15))));
        }
        FitnessBreakdown fitness = new FitnessBreakdown(violations, cost);
        var result = new OptimizationResult(new Schedule(appointments), fitness,
                List.of(new FitnessBreakdown(2, 40), fitness),
                violations == 0 ? OptimizationStatus.FEASIBLE : OptimizationStatus.NO_FEASIBLE_SOLUTION_FOUND,
                StoppingPolicy.StopReason.ITERATION_LIMIT, 2, 3, Duration.ofSeconds(seed), Duration.ofSeconds(seed));
        var metadata = new ScheduleSnapshot.RunMetadata(code, "reference.hospital", MONDAY, ALGORITHM,
                "{\"seed\":" + seed + ",\"engine\":{\"tenure\":" + tenure + "}}", seed);
        schedules.saveResult(metadata, result, Set.of(1L));
    }

    private static OptimizationProblem problem() {
        var window = new TimeSlot(MONDAY.atTime(9, 0), MONDAY.atTime(10, 0));
        var requests = List.of(new AppointmentRequest(1, new Patient(1, "One"), "CARDIOLOGY", 15, 3, List.of(window), Set.of()),
                new AppointmentRequest(2, new Patient(2, "Two"), "CARDIOLOGY", 15, 1, List.of(window), Set.of()));
        return new OptimizationProblem(List.of(new Doctor(1, "Doctor", "CARDIOLOGY", List.of(window), List.of())),
                List.of(new Room(1, "Room", Set.of())), requests);
    }

    private static Instance instance() {
        return new Instance("two", "reference.hospital", MONDAY, 2, "{\"schemaVersion\":1,\"source\":\"test\"}");
    }

    private static ExperimentSnapshot snapshot(String code, Instance instance, List<Run> runs) {
        return new ExperimentSnapshot(code, "Reference comparison", "{\"budgetSeconds\":5}", List.of(instance), runs);
    }

    private long count(String table) throws Exception {
        try (var c = dataSource.getConnection(); var s = c.createStatement();
             var r = s.executeQuery("SELECT count(*) FROM hospital." + table)) {
            r.next();
            return r.getLong(1);
        }
    }
}
