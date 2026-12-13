package com.hospitalscheduler.service;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.repository.*;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static com.hospitalscheduler.service.ServiceFixtures.*;
import static com.hospitalscheduler.service.ReschedulingFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class ReschedulingServiceTest {
    private final ReschedulingService service = new ReschedulingService(MONDAY);
    @Test void absenceStartsFromCurrentCanonicalAssignmentsAndReevaluatesBeforeAfter() {
        var f = new Fixture(updated(true, false), Set.of());
        var prepared = service.prepare(f.optimization, f.source, Set.of());
        assertEquals(1, f.loads.get()); assertEquals(1, f.mappings.get());
        assertEquals(CanonicalScheduleSerializer.serialize(f.original), CanonicalScheduleSerializer.serialize(prepared.prepared().initialSchedule()));
        assertSame(prepared.prepared().problem().getDoctors().get(0), prepared.prepared().initialSchedule().getAppointments().get(0).getDoctor());
        assertFalse(prepared.prepared().initialSchedule().getAppointments().get(0).getDoctor().isAvailable(f.original.getAppointments().get(0).getTimeSlot()));
        var plan = service.planBaseFitness(f.optimization, prepared, "absence-candidate", config("greedy.v1", 10));
        var completed = plan.completed(plan.optimizer().optimize(plan.request(new RunControl()), p -> { }));
        var diagnostics = service.diagnostics(prepared, completed);
        assertTrue(diagnostics.before().hardViolations() > f.source.snapshot().finalFitness().hardViolations());
        assertEquals(0, diagnostics.after().hardViolations()); assertEquals(completed.result().bestFitness(), diagnostics.after());
        assertFalse(diagnostics.changedRequestIds().isEmpty()); assertEquals(diagnostics.changedRequestIds().size(), diagnostics.changedCount());
        assertEquals(0, f.saves.get()); assertSame(f.source, prepared.source());
        assertEquals(99, prepared.source().id()); assertEquals(ScheduleSnapshot.Status.CONFIRMED, prepared.source().status());
        assertTrue(f.original.getAppointments().get(0).getDoctor().isAvailable(f.original.getAppointments().get(0).getTimeSlot()));
    }
    @Test void urgentInsertionPreservesOldTripletsAndExcludesNewRequestFromChanges() {
        var f = new Fixture(updated(false, true), Set.of(1L));
        var prepared = service.prepare(f.optimization, f.source, Set.of());
        assertEquals(3, prepared.prepared().initialSchedule().getAppointments().size());
        assertTrue(ScheduleCompletenessValidator.isComplete(prepared.prepared().problem(), prepared.prepared().initialSchedule()));
        assertEquals(0, service.countChangedAssignments(f.original, prepared.prepared().initialSchedule()));
        var plan = service.planBaseFitness(f.optimization, prepared, "urgent-candidate", config("greedy.v1", 10));
        var completed = plan.completed(plan.optimizer().optimize(plan.request(new RunControl()), p -> { }));
        assertEquals(Set.of(1L), completed.prepared().lockedRequestIds());
        var old = f.original.getAppointments().get(0);
        var locked = completed.result().bestSchedule().getAppointments().stream().filter(a -> a.getRequest().getId() == 1).findFirst().orElseThrow();
        assertEquals(old.getTimeSlot().getStart(), locked.getTimeSlot().getStart());
        var diagnostics = service.diagnostics(prepared, completed);
        assertFalse(diagnostics.changedRequestIds().contains(3L)); assertEquals(0, diagnostics.after().hardViolations());
    }
    @Test void incompatiblePersistedLocksAreExplicitAndNeverUnlocked() {
        var f = new Fixture(updated(true, false), Set.of(1L));
        var error = assertThrows(IllegalArgumentException.class, () -> service.prepare(f.optimization, f.source, Set.of()));
        assertTrue(error.getMessage().contains("1")); assertEquals(0, f.saves.get());
        assertTrue(f.source.snapshot().assignments().get(0).locked());
    }
    @Test void countingTracksDoctorRoomAndStartButNotNewRequestsOrEndAlone() {
        var f = new Fixture(updated(false, true), Set.of());
        var original = f.original; var first = original.getAppointments().get(0);
        List<Appointment> changes = List.of(
                new Appointment(first.getRequest(), new Doctor(2, "Other", "cardio", List.of(), List.of()), first.getRoom(), first.getTimeSlot()),
                new Appointment(first.getRequest(), first.getDoctor(), new Room(2, "Other", Set.of()), first.getTimeSlot()),
                new Appointment(first.getRequest(), first.getDoctor(), first.getRoom(), new TimeSlot(MONDAY.atTime(10, 0), MONDAY.atTime(10, 30))));
        for (var changed : changes) assertEquals(Set.of(1L), service.changedRequestIds(original, new Schedule(List.of(changed, original.getAppointments().get(1)))));
        var endOnly = new Appointment(first.getRequest(), first.getDoctor(), first.getRoom(), new TimeSlot(first.getTimeSlot().getStart(), first.getTimeSlot().getEnd().plusMinutes(15)));
        assertEquals(0, service.countChangedAssignments(original, new Schedule(List.of(endOnly, original.getAppointments().get(1)))));
        assertThrows(IllegalArgumentException.class, () -> service.changedRequestIds(original, new Schedule(List.of(first))));
    }
    @Test void diagnosticStabilityOrderIsHardThenChangesThenSoftWithoutChangingSharedFitness() {
        var base = new FitnessBreakdown(0, 0);
        var stable = new ReschedulingService.Diagnostics(base, new FitnessBreakdown(0, 1000), Set.of());
        var moved = new ReschedulingService.Diagnostics(base, new FitnessBreakdown(0, 0), Set.of(1L));
        var infeasible = new ReschedulingService.Diagnostics(base, new FitnessBreakdown(1, 0), Set.of());
        assertTrue(stable.compareStability(moved) < 0); assertTrue(moved.compareStability(infeasible) < 0);
        var cheaper = new ReschedulingService.Diagnostics(base, new FitnessBreakdown(0, 1), Set.of());
        assertTrue(cheaper.compareStability(stable) < 0);
        assertTrue(moved.after().isBetterThan(stable.after())); // Optimizers still use the unchanged base (H,S) contract.
    }
    @Test void explicitCandidateSavePreservesConfirmedSourceAndAllExecutionFields() {
        var f = new Fixture(updated(false, true), Set.of(1L)); var prepared = service.prepare(f.optimization, f.source, Set.of());
        assertThrows(IllegalArgumentException.class, () -> service.planBaseFitness(f.optimization, prepared, f.source.snapshot().code(), config("greedy.v1", 10)));
        var plan = service.planBaseFitness(f.optimization, prepared, "new-version", config("greedy.v1", 10));
        var completed = plan.completed(plan.optimizer().optimize(plan.request(new RunControl()), p -> { }));
        assertEquals(0, f.saves.get()); var saved = service.saveCandidate(f.optimization, prepared, completed);
        assertEquals(1, f.saves.get()); assertEquals(ScheduleSnapshot.Status.CANDIDATE, saved.stored().status());
        assertSame(f.source, f.schedules.load(f.source.snapshot().code()).orElseThrow());
        assertEquals(ScheduleSnapshot.Status.CONFIRMED, f.source.status()); assertEquals(99, f.source.id());
        assertEquals(completed.result().evaluationCount(), saved.result().evaluationCount());
        assertEquals(completed.result().history(), saved.result().history());
        assertEquals(completed.result().activeElapsed(), saved.result().activeElapsed());
        assertEquals(plan.settings().metadata().parametersJson(), saved.stored().snapshot().parametersJson());
    }
    @Test void runManagerAndStoppingRemainDeterministicAndIndependent() throws Exception {
        var f = new Fixture(updated(true, true), Set.of()); var prepared = service.prepare(f.optimization, f.source, Set.of());
        var plan = service.planBaseFitness(f.optimization, prepared, "run", config("ga.v1", 2));
        try (var manager = new DefaultRunManager(2, 2)) {
            var first = manager.submit(plan.optimizer(), plan::request, event -> { });
            var second = manager.submit(plan.optimizer(), plan::request, event -> { });
            var a = first.result().toCompletableFuture().get(10, TimeUnit.SECONDS);
            var b = second.result().toCompletableFuture().get(10, TimeUnit.SECONDS);
            assertNotEquals(first.id(), second.id()); assertEquals(a.history(), b.history());
            assertEquals(a.evaluationCount(), b.evaluationCount()); assertEquals(2, a.completedIterations());
            assertEquals(CanonicalScheduleSerializer.serialize(a.bestSchedule()), CanonicalScheduleSerializer.serialize(b.bestSchedule()));
        }
        var zero = service.planBaseFitness(f.optimization, prepared, "zero", config("greedy.v1", 0));
        var result = zero.optimizer().optimize(zero.request(new RunControl()), p -> { });
        assertEquals(1, result.evaluationCount()); assertEquals(0, result.completedIterations());
        var cancelled = new RunControl(); cancelled.cancel();
        assertEquals(StoppingPolicy.StopReason.CANCELLED, plan.optimizer().optimize(plan.request(cancelled), p -> { }).stopReason());
        assertEquals(0, f.saves.get());
    }
    @Test void integratedBranchAndBoundCanBeSelectedWithCompatibleLocks() {
        var f = new Fixture(updated(false, false), Set.of(1L)); var prepared = service.prepare(f.optimization, f.source, Set.of());
        var plan = service.planBaseFitness(f.optimization, prepared, "bb", config("bb.v1", 0));
        assertDoesNotThrow(() -> plan.completed(plan.optimizer().optimize(plan.request(new RunControl()), p -> { })));
    }
    @Test void removedReferencesDurationChangesWrongWeeksAndUnknownLocksAreRejected() {
        var f = new Fixture(updated(false, false), Set.of()); var p = f.originalProblem;
        var removed = new OptimizationProblem(p.getDoctors(), p.getRooms(), List.of(p.getRequests().get(0)));
        assertThrows(IllegalArgumentException.class, () -> service.prepareInitialSchedule(removed, f.original, Set.of()));
        var q = p.getRequests().get(0);
        var changed = new AppointmentRequest(q.getId(), q.getPatient(), q.getSpecialty(), 45, q.getUrgency(), q.getAvailableSlots(), q.getRequiredEquipment());
        var durations = new OptimizationProblem(p.getDoctors(), p.getRooms(), List.of(changed, p.getRequests().get(1)));
        assertThrows(IllegalArgumentException.class, () -> service.prepareInitialSchedule(durations, f.original, Set.of(1L)));
        assertThrows(IllegalArgumentException.class, () -> service.prepareInitialSchedule(p, f.original, Set.of(99L)));
        assertThrows(IllegalArgumentException.class, () -> new ReschedulingService(MONDAY.plusWeeks(1)).prepare(f.optimization, f.source, Set.of()));
    }
    @Test void candidateSaveRejectsForgedFitnessBeforeWriting() {
        var f = new Fixture(updated(true, false), Set.of()); var prepared = service.prepare(f.optimization, f.source, Set.of());
        var plan = service.planBaseFitness(f.optimization, prepared, "forged", config("greedy.v1", 0));
        var schedule = prepared.prepared().initialSchedule();
        var fake = new OptimizationResult(schedule, new FitnessBreakdown(0, 0), List.of(new FitnessBreakdown(0, 0)),
                OptimizationStatus.FEASIBLE, StoppingPolicy.StopReason.ITERATION_LIMIT, 0, 1, Duration.ZERO, Duration.ZERO);
        assertThrows(IllegalArgumentException.class, () -> service.saveCandidate(f.optimization, prepared, plan.completed(fake)));
        assertEquals(0, f.saves.get());
    }

}
