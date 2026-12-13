package com.hospitalscheduler.service;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import com.hospitalscheduler.optimization.common.EvaluatedSchedule;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.hospitalscheduler.service.ServiceFixtures.*;
import static com.hospitalscheduler.service.ReschedulingFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class ScheduleServiceTest {
    @Test void immutableMoveRecomputesFitnessAndPreservesOriginal() {
        var f = new Fixture(updated(false, false), Set.of()); AtomicInteger calls = new AtomicInteger();
        var editor = new ScheduleService(MONDAY, (p, s) -> { calls.incrementAndGet(); return new DefaultFitnessEvaluator().evaluate(p, s); });
        var original = editor.evaluate(f.originalProblem, f.original, Set.of());
        var changed = editor.edit(f.originalProblem, original, new MoveDescriptor.MoveAppointment(1, MONDAY.atTime(8, 0)));
        assertEquals(2, calls.get()); assertNotSame(original.schedule(), changed.schedule());
        assertEquals(MONDAY.atTime(9, 0), f.original.getAppointments().get(0).getTimeSlot().getStart());
        assertEquals(new DefaultFitnessEvaluator().evaluate(f.originalProblem, changed.schedule()), changed.evaluated().fitness());
    }
    @Test void lockAndExplicitUnlockAreImmutableAndLockedMovesAreRejected() {
        var f = new Fixture(updated(false, false), Set.of()); var editor = new ScheduleService(MONDAY, new DefaultFitnessEvaluator());
        var original = editor.evaluate(f.originalProblem, f.original, Set.of());
        var locked = editor.withLock(f.originalProblem, original, 1, true);
        assertTrue(original.lockedRequestIds().isEmpty()); assertEquals(Set.of(1L), locked.lockedRequestIds());
        var move = new MoveDescriptor.MoveAppointment(1, MONDAY.atTime(8, 0));
        assertThrows(IllegalArgumentException.class, () -> editor.edit(f.originalProblem, locked, move));
        var unlocked = editor.withLock(f.originalProblem, locked, 1, false);
        assertDoesNotThrow(() -> editor.edit(f.originalProblem, unlocked, move));
        assertEquals(Set.of(1L), locked.lockedRequestIds());
        assertThrows(IllegalArgumentException.class, () -> editor.withLock(f.originalProblem, original, 99, true));
    }
    @Test void conflictsAreVisibleAndConfirmationCheckRecomputesInsteadOfTrustingCachedFitness() {
        var f = new Fixture(updated(false, false), Set.of()); var editor = new ScheduleService(MONDAY, new DefaultFitnessEvaluator());
        var initial = editor.evaluate(f.originalProblem, f.original, Set.of());
        assertEquals(0, editor.requireFeasibleForConfirmation(f.originalProblem, initial).fitness().hardViolations());
        var conflict = editor.edit(f.originalProblem, initial, new MoveDescriptor.MoveAppointment(2, MONDAY.atTime(9, 0)));
        assertTrue(conflict.evaluated().fitness().hardViolations() > 0);
        var forged = new ScheduleService.State(new EvaluatedSchedule(conflict.schedule(), new FitnessBreakdown(0, 0)), Set.of());
        assertThrows(IllegalStateException.class, () -> editor.requireFeasibleForConfirmation(f.originalProblem, forged));
        assertThrows(IllegalArgumentException.class, () -> editor.withLock(f.originalProblem,
                editor.withLock(f.originalProblem, conflict, 1, true), 2, true));
        assertEquals(0, f.saves.get());
    }
    @Test void gridAndCanonicalDataAreValidatedBeforeScoring() {
        var f = new Fixture(updated(false, false), Set.of()); AtomicInteger calls = new AtomicInteger();
        var editor = new ScheduleService(MONDAY, (p, s) -> { calls.incrementAndGet(); return new FitnessBreakdown(0, 0); });
        var initial = editor.evaluate(f.originalProblem, f.original, Set.of());
        assertThrows(IllegalArgumentException.class, () -> editor.edit(f.originalProblem, initial,
                new MoveDescriptor.MoveAppointment(1, MONDAY.atTime(8, 1))));
        assertThrows(IllegalArgumentException.class, () -> editor.edit(f.originalProblem, initial,
                new MoveDescriptor.MoveAppointment(1, MONDAY.minusDays(1).atTime(8, 0))));
        var a = f.original.getAppointments().get(0);
        var spoofed = new Schedule(List.of(new Appointment(a.getRequest(), new Doctor(a.getDoctor().getId(), "Doctor", "other", List.of(), List.of()),
                a.getRoom(), a.getTimeSlot()), f.original.getAppointments().get(1)));
        assertThrows(IllegalArgumentException.class, () -> editor.evaluate(f.originalProblem, spoofed, Set.of()));
        assertEquals(1, calls.get());
    }
    @Test void reschedulingDiagnosticsRejectChangedLocks() {
        var f = new Fixture(updated(false, false), Set.of());
        var moved = new MoveDescriptor.MoveAppointment(1, MONDAY.atTime(8, 0)).applyTo(f.original, f.originalProblem, Set.of());
        assertThrows(IllegalArgumentException.class, () -> new ReschedulingService(MONDAY).diagnostics(f.originalProblem, f.original,
                f.original, moved, Set.of(1L), new DefaultFitnessEvaluator()));
    }
}
