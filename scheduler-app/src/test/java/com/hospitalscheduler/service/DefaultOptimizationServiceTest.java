package com.hospitalscheduler.service;

import com.hospitalscheduler.model.Schedule;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.config.*;
import com.hospitalscheduler.persistence.CoreModelMapper;
import com.hospitalscheduler.repository.*;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.hospitalscheduler.service.ServiceFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class DefaultOptimizationServiceTest {
    @Test void registeredLocalSearchPlansRunThroughManagerAndPersistConfiguration() throws Exception {
        var service = service(week());
        var prepared = service.prepare("hospital", MONDAY, Optional.empty(), Set.of(1L));
        for (var entry : Map.of("hc.v1", "{\"strategy\":\"FIRST_IMPROVEMENT\",\"maxRestarts\":1,\"restartSteps\":2}",
                "tabu.v1", "{\"tenure\":3,\"aspiration\":false,\"diversification\":true,\"diversificationAfter\":2}",
                "sa.v1", "{\"cooling\":\"LINEAR\",\"step\":2,\"autoCalibrateT0\":true,\"calibrationSamples\":2,\"reheatingEnabled\":true}").entrySet()) {
            var config = new OptimizationConfiguration(entry.getKey(), 42, 3, Optional.empty(), OptionalInt.empty(),
                    this.config.weights(), "structural-seed.v1", entry.getValue());
            var plan = service.plan(prepared, service.settings(prepared, entry.getKey(), config));
            try (var manager = new DefaultRunManager(1, 1)) {
                var handle = manager.submit(plan.optimizer(), plan::request, event -> { });
                var result = handle.result().toCompletableFuture().get(5, java.util.concurrent.TimeUnit.SECONDS);
                var completed = plan.completed(result);
                assertFalse(new DefaultFitnessEvaluator().evaluate(prepared.problem(), prepared.initialSchedule()).isBetterThan(result.bestFitness()));
                assertTrue(result.evaluationCount() > 0);
                var saved = service.save(completed);
                assertEquals(config, new OptimizationConfigurationCodec().decode(saved.stored().snapshot().parametersJson()));
                var reloaded = service.load(entry.getKey(), prepared.problem()).orElseThrow();
                assertResult(result, reloaded.result()); assertEquals(Set.of(1L), reloaded.lockedRequestIds());
            }
        }
    }
    @Test void experimentRunnerExecutesRegistryFactoriesForLocalSearch() {
        var request = ServiceFixtures.request(new RunControl());
        var instance = new com.hospitalscheduler.experiments.ExperimentRunner.ExperimentInstance("registry", MONDAY,
                request.problem(), request.initialSchedule(), request.lockedRequestIds(), null);
        var registry = OptimizerRegistry.implemented();
        var algorithms = List.of("hc.v1", "tabu.v1", "sa.v1").stream().map(id ->
                new com.hospitalscheduler.experiments.ExperimentRunner.AlgorithmSpec(id, "defaults", day -> registry.create(id, day, "{}"))).toList();
        var rows = new com.hospitalscheduler.experiments.ExperimentRunner().runMatrix(
                List.of(instance), algorithms, List.of(42L), request.fitnessEvaluator(), new StoppingPolicy(3, Optional.empty(), OptionalInt.empty()));
        assertEquals(3, rows.size());
        for (var row : rows) { assertTrue(row.succeeded(), row.errorMessage()); assertTrue(row.evaluationCount() > 0); }
    }
    private final AtomicInteger loads = new AtomicInteger(), mappings = new AtomicInteger();
    private final Schedules schedules = new Schedules();
    private final OptimizationConfiguration config = new OptimizationConfiguration("greedy.v1", 42, 100,
            Optional.empty(), OptionalInt.empty(), new OptimizationConfiguration.Weights(1, 1, 1), "structural-seed.v1");
    private DefaultOptimizationService service(HospitalWeek week) {
        HospitalRepository hospitals = (HospitalRepository) Proxy.newProxyInstance(HospitalRepository.class.getClassLoader(),
                new Class<?>[]{HospitalRepository.class}, (proxy, method, args) -> {
                    if (method.getName().equals("loadWeek")) { loads.incrementAndGet(); return Optional.ofNullable(week); }
                    throw new AssertionError("Unexpected repository method: " + method.getName());
                });
        return new DefaultOptimizationService(hospitals, schedules, w -> {
            mappings.incrementAndGet(); return new CoreModelMapper().toProblem(w);
        }, OptimizerRegistry.implemented());
    }
    @Test void completeWorkflowPreservesAllResultFieldsMetadataAndCanonicalLocks() {
        var service = service(week());
        var prepared = service.prepare("hospital", MONDAY, Optional.empty(), Set.of(1L));
        assertEquals(1, loads.get()); assertEquals(1, mappings.get());
        var settings = service.settings(prepared, "candidate", config);
        var completed = service.execute(prepared, settings, new RunControl(), p -> { });
        assertEquals(0, schedules.saves); assertEquals(0, completed.result().bestFitness().hardViolations());
        var saved = service.save(completed);
        assertEquals(1, schedules.saves); assertEquals(ScheduleSnapshot.Status.CANDIDATE, saved.stored().status());
        var loaded = service.load("candidate", prepared.problem()).orElseThrow();
        assertResult(completed.result(), loaded.result());
        assertEquals(settings.metadata().parametersJson(), loaded.stored().snapshot().parametersJson());
        assertEquals(Set.of(1L), loaded.lockedRequestIds());
        assertSame(prepared.problem().getRequests().get(0), loaded.schedule().getAppointments().get(0).getRequest());
        var restored = service.prepare("hospital", MONDAY, Optional.of("candidate"), Set.of(2L));
        assertEquals(Set.of(1L, 2L), restored.lockedRequestIds());
        assertEquals(CanonicalScheduleSerializer.serialize(completed.result().bestSchedule()), CanonicalScheduleSerializer.serialize(restored.initialSchedule()));
    }
    @Test void geneticSettingsExecuteAndPersistWithoutLosingEngineOptions() {
        var service = service(week());
        var prepared = service.prepare("hospital", MONDAY, Optional.empty(), Set.of(1L));
        var ga = new OptimizationConfiguration("ga.v1", 42, 2, Optional.empty(), OptionalInt.empty(),
                config.weights(), "structural-seed.v1", "{\"populationSize\":4,\"selection\":\"ROULETTE\",\"repairAttempts\":2}");
        var settings = service.settings(prepared, "genetic", ga);
        assertEquals(ga.engineConfigJson(), settings.engineConfigJson());
        var result = service.execute(prepared, settings, new RunControl(), p -> { });
        assertEquals(2, result.result().completedIterations()); assertEquals(0, schedules.saves);
        var saved = service.save(result);
        assertEquals(ga, new OptimizationConfigurationCodec().decode(saved.stored().snapshot().parametersJson()));
        var loaded = service.load("genetic", prepared.problem()).orElseThrow();
        assertResult(result.result(), loaded.result()); assertEquals(Set.of(1L), loaded.lockedRequestIds());
        assertThrows(IllegalArgumentException.class, () -> service.plan(prepared, new OptimizationService.RunSettings(
                settings.metadata(), "{\"populationSize\":5}", settings.parameters(), settings.stoppingPolicy(), settings.evaluator())));
    }
    @Test void missingWeekAndSavedScheduleAreExplicitErrors() {
        assertThrows(NoSuchElementException.class, () -> service(null).prepare("hospital", MONDAY, Optional.empty(), Set.of()));
        var service = service(week());
        assertThrows(NoSuchElementException.class, () -> service.prepare("hospital", MONDAY, Optional.of("missing"), Set.of()));
        assertTrue(service.load("missing", new CoreModelMapper().toProblem(week())).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> service.prepare("hospital", MONDAY.plusDays(1), Optional.empty(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> service.prepare("other", MONDAY, Optional.empty(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> service.prepare("hospital", MONDAY, Optional.empty(), Set.of(99L)));
    }
    @Test void unsavedEntitiesAreRejectedRatherThanAssignedNewIds() {
        HospitalWeek w = week();
        var unsaved = new HospitalWeek(new HospitalWeek.Hospital(0, "hospital", "Hospital", ZoneOffset.UTC), MONDAY,
                w.departments(), w.specialties(), w.doctors(), w.roomTypes(), w.equipment(), w.rooms(), w.patients(), w.requests());
        assertThrows(IllegalArgumentException.class, () -> service(unsaved).prepare("hospital", MONDAY, Optional.empty(), Set.of()));
    }
    @Test void validatesEnvelopeAgainstTypedSettingsAndEvaluator() {
        var service = service(week()); var p = service.prepare("hospital", MONDAY, Optional.empty(), Set.of());
        var s = service.settings(p, "candidate", config);
        var metadata = new ScheduleSnapshot.RunMetadata("candidate", "hospital", MONDAY, s.metadata().algorithm(),
                s.metadata().parametersJson().replace("\"seed\":42", "\"seed\":43"), 42);
        assertThrows(IllegalArgumentException.class, () -> service.plan(p, new OptimizationService.RunSettings(metadata, "{}", s.parameters(), s.stoppingPolicy(), s.evaluator())));
        assertThrows(IllegalArgumentException.class, () -> service.plan(p, new OptimizationService.RunSettings(s.metadata(), "{\"ignored\":true}", s.parameters(), s.stoppingPolicy(), s.evaluator())));
        assertThrows(IllegalArgumentException.class, () -> service.plan(p, new OptimizationService.RunSettings(s.metadata(), "{}", s.parameters(), s.stoppingPolicy(), new DefaultFitnessEvaluator())));
    }
    @Test void saveFailureIsNotRetriedAndSuccessfulSaveHasIdentityOnReadBackFailure() {
        var service = service(week()); var p = service.prepare("hospital", MONDAY, Optional.empty(), Set.of());
        var completed = service.execute(p, service.settings(p, "candidate", config), new RunControl(), progress -> { });
        schedules.failSave = true;
        assertThrows(ScheduleRepositoryException.class, () -> service.save(completed)); assertEquals(1, schedules.saves);
        schedules.failSave = false; schedules.failLoad = true;
        var failure = assertThrows(DefaultOptimizationService.SavedCandidateVerificationException.class, () -> service.save(completed));
        assertEquals("candidate", failure.scheduleCode()); assertEquals(2, schedules.saves);
        assertTrue(schedules.delegate.load("candidate").isPresent());
    }
    @Test void repeatedFixedQuotaRunsAreDeterministicAndNeverSaveImplicitly() {
        var service = service(week()); var p = service.prepare("hospital", MONDAY, Optional.empty(), Set.of());
        var s = service.settings(p, "candidate", config);
        var first = service.execute(p, s, new RunControl(), progress -> { });
        var second = service.execute(p, s, new RunControl(), progress -> { });
        assertEquals(CanonicalScheduleSerializer.serialize(first.result().bestSchedule()), CanonicalScheduleSerializer.serialize(second.result().bestSchedule()));
        assertEquals(first.result().bestFitness(), second.result().bestFitness()); assertEquals(0, schedules.saves);
    }
    @Test void jsonWhitespaceChangesOnReadBackDoNotLoseMetadataSemantics() {
        var service = service(week()); var p = service.prepare("hospital", MONDAY, Optional.empty(), Set.of());
        var completed = service.execute(p, service.settings(p, "candidate", config), new RunControl(), progress -> { });
        schedules.reformatJson = true;
        assertResult(completed.result(), service.save(completed).result());
    }
    @Test void actualConcurrentGreedyPlansProduceIndependentDeterministicResults() throws Exception {
        var service = service(week()); var p = service.prepare("hospital", MONDAY, Optional.empty(), Set.of(1L));
        var a = service.plan(p, service.settings(p, "first", config));
        var b = service.plan(p, service.settings(p, "second", config));
        try (var manager = new DefaultRunManager(2, 2)) {
            RunHandle one = manager.submit(a.optimizer(), a::request, e -> { });
            RunHandle two = manager.submit(b.optimizer(), b::request, e -> { });
            var first = one.result().thenApply(a::completed).toCompletableFuture().get(3, java.util.concurrent.TimeUnit.SECONDS);
            var second = two.result().thenApply(b::completed).toCompletableFuture().get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertNotSame(a.optimizer(), b.optimizer()); assertNotEquals(one.id(), two.id());
            assertEquals(CanonicalScheduleSerializer.serialize(first.result().bestSchedule()), CanonicalScheduleSerializer.serialize(second.result().bestSchedule()));
            assertEquals(first.result().evaluationCount(), second.result().evaluationCount()); assertEquals(0, schedules.saves);
        }
    }
    @Test void initializationPolicyAndIncompatibleLocksAreRejectedExplicitly() {
        var service = service(week()); var p = service.prepare("hospital", MONDAY, Optional.empty(), Set.of());
        var savedPolicy = new OptimizationConfiguration("greedy.v1", 42, 100, Optional.empty(), OptionalInt.empty(), config.weights(), "saved-schedule.v1");
        assertThrows(IllegalArgumentException.class, () -> service.settings(p, "candidate", savedPolicy));
        assertThrows(IllegalArgumentException.class, () -> service.prepare("hospital", MONDAY, Optional.empty(), Set.of(1L, 2L)));
    }
    @Test void alteredStoredInstantsAreReportedAfterTheWriteWithoutRetrying() {
        var service = service(week()); var p = service.prepare("hospital", MONDAY, Optional.empty(), Set.of());
        var completed = service.execute(p, service.settings(p, "candidate", config), new RunControl(), progress -> { });
        schedules.corruptInstants = true;
        var failure = assertThrows(DefaultOptimizationService.SavedCandidateVerificationException.class, () -> service.save(completed));
        assertEquals("candidate", failure.scheduleCode()); assertEquals(1, schedules.saves);
    }
    static void assertResult(OptimizationResult expected, OptimizationResult actual) {
        assertEquals(CanonicalScheduleSerializer.serialize(expected.bestSchedule()), CanonicalScheduleSerializer.serialize(actual.bestSchedule()));
        assertEquals(expected.bestFitness(), actual.bestFitness()); assertEquals(expected.history(), actual.history());
        assertEquals(expected.status(), actual.status()); assertEquals(expected.stopReason(), actual.stopReason());
        assertEquals(expected.completedIterations(), actual.completedIterations()); assertEquals(expected.evaluationCount(), actual.evaluationCount());
        assertEquals(expected.activeElapsed(), actual.activeElapsed()); assertEquals(expected.wallElapsed(), actual.wallElapsed());
    }
    private static final class Schedules implements ScheduleRepository {
        final InMemoryScheduleRepository delegate = new InMemoryScheduleRepository(ZoneOffset.UTC);
        int saves; boolean failSave, failLoad, reformatJson, corruptInstants;
        @Override public ScheduleSnapshot.StoredResult saveResult(ScheduleSnapshot.RunMetadata metadata, OptimizationResult result, Set<Long> locks) {
            saves++; if (failSave) throw new ScheduleRepositoryException("write failed", new IllegalStateException());
            return delegate.saveResult(metadata, result, locks);
        }
        @Override public Optional<ScheduleSnapshot.StoredResult> loadResult(String code, OptimizationProblem problem) {
            if (failLoad) throw new ScheduleRepositoryException("read failed", new IllegalStateException());
            var loaded = delegate.loadResult(code, problem);
            if ((!reformatJson && !corruptInstants) || loaded.isEmpty()) return loaded;
            var r = loaded.get(); var s = r.stored(); var old = s.snapshot();
            var assignments = corruptInstants ? old.assignments().stream().map(a -> new ScheduleSnapshot.Assignment(a.requestId(), a.doctorId(), a.roomId(),
                    a.startsAt().plusSeconds(900), a.endsAt().plusSeconds(900), a.locked())).toList() : old.assignments();
            var snapshot = new ScheduleSnapshot(old.code(), old.hospitalCode(), old.startsOn(), old.algorithm(),
                    reformatJson ? old.parametersJson().replace(":", ": ") : old.parametersJson(),
                    old.randomSeed(), old.finalFitness(), assignments, old.history(), old.optimizerStatus());
            return Optional.of(new ScheduleSnapshot.StoredResult(new ScheduleSnapshot.Stored(s.id(), snapshot, s.status(), s.createdAt(), s.legacyFitness()), r.result(), r.lockedRequestIds()));
        }
        @Override public Optional<Schedule> loadSchedule(String code, OptimizationProblem problem) { return delegate.loadSchedule(code, problem); }
        @Override public ScheduleSnapshot.Stored saveCandidate(ScheduleSnapshot candidate) { return delegate.saveCandidate(candidate); }
        @Override public Optional<ScheduleSnapshot.Stored> load(String code) { return delegate.load(code); }
        @Override public List<ScheduleSnapshot.Stored> loadWeek(String code, LocalDate monday) { return delegate.loadWeek(code, monday); }
    }
}
