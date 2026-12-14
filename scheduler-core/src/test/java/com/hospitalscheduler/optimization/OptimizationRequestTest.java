package com.hospitalscheduler.optimization;

import com.hospitalscheduler.model.*;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class OptimizationRequestTest {
    private final AppointmentRequest consultation = new AppointmentRequest(1, new Patient(1, "Patient"),
            "Cardiology", 15, 1, List.of(), Set.of());
    private final Doctor doctor = new Doctor(1, "Doctor", "Cardiology", List.of(), List.of());
    private final Room room = new Room(1, "Room", Set.of());
    private final OptimizationProblem problem = new OptimizationProblem(List.of(doctor), List.of(room), List.of(consultation));
    private final OptimizationParameters parameters = new OptimizationParameters(42, 5);
    private final FitnessEvaluator evaluator = (p, s) -> new FitnessBreakdown(0, 0);
    private final StoppingPolicy policy = new StoppingPolicy(5, Optional.empty(), OptionalInt.empty());
    private final RunControl control = new RunControl(() -> 0);
    private final Schedule initial = new Schedule(List.of(new Appointment(consultation, doctor, room,
            new TimeSlot(LocalDateTime.of(2026, 11, 23, 9, 0), LocalDateTime.of(2026, 11, 23, 9, 15)))));

    @Test
    void storesDependenciesAndCopiesLocks() {
        var locks = new HashSet<>(Set.of(1L));
        var request = new OptimizationRequest(problem, parameters, evaluator, initial, locks, policy, control);
        locks.clear();
        assertEquals(Set.of(1L), request.lockedRequestIds());
        assertThrows(UnsupportedOperationException.class, () -> request.lockedRequestIds().clear());
        assertSame(problem, request.problem());
        assertSame(parameters, request.parameters());
        assertSame(evaluator, request.fitnessEvaluator());
        assertSame(initial, request.initialSchedule());
        assertSame(policy, request.stoppingPolicy());
        assertSame(control, request.runControl());
        assertThrows(IllegalArgumentException.class, () ->
                new MoveDescriptor.MoveAppointment(1, LocalDateTime.of(2026, 11, 23, 10, 0))
                        .applyTo(initial, problem, request.lockedRequestIds()));
    }

    @Test
    void rejectsNullComponentsAndNullLockElements() {
        assertAll(
                () -> assertThrows(NullPointerException.class, () -> new OptimizationRequest(null, parameters, evaluator, initial, Set.of(), policy, control)),
                () -> assertThrows(NullPointerException.class, () -> new OptimizationRequest(problem, null, evaluator, initial, Set.of(), policy, control)),
                () -> assertThrows(NullPointerException.class, () -> new OptimizationRequest(problem, parameters, null, initial, Set.of(), policy, control)),
                () -> assertThrows(NullPointerException.class, () -> new OptimizationRequest(problem, parameters, evaluator, null, Set.of(), policy, control)),
                () -> assertThrows(NullPointerException.class, () -> new OptimizationRequest(problem, parameters, evaluator, initial, null, policy, control)),
                () -> assertThrows(NullPointerException.class, () -> new OptimizationRequest(problem, parameters, evaluator, initial, Set.of(), null, control)),
                () -> assertThrows(NullPointerException.class, () -> new OptimizationRequest(problem, parameters, evaluator, initial, Set.of(), policy, null)),
                () -> assertThrows(NullPointerException.class, () -> new OptimizationRequest(problem, parameters, evaluator, initial,
                        new HashSet<>(java.util.Arrays.asList((Long) null)), policy, control)));
    }

    @Test
    void rejectsInvalidProblemIncompleteStartUnknownLocksAndConflictingLimits() {
        var invalid = new OptimizationProblem(List.of(), List.of(room), List.of(consultation));
        assertThrows(IllegalArgumentException.class, () -> new OptimizationRequest(invalid, parameters, evaluator, initial, Set.of(), policy, control));
        assertThrows(IllegalArgumentException.class, () -> new OptimizationRequest(problem, parameters, evaluator,
                new Schedule(List.of()), Set.of(), policy, control));
        assertThrows(IllegalArgumentException.class, () -> new OptimizationRequest(problem, parameters, evaluator, initial, Set.of(99L), policy, control));
        assertThrows(IllegalArgumentException.class, () -> new OptimizationRequest(problem, parameters, evaluator, initial, Set.of(),
                new StoppingPolicy(6, Optional.empty(), OptionalInt.empty()), control));
    }

    @Test
    void acceptsCompleteEmptyProblemWithoutInventingAssignments() {
        var empty = new OptimizationProblem(List.of(), List.of(), List.of());
        assertDoesNotThrow(() -> new OptimizationRequest(empty, parameters, evaluator, new Schedule(List.of()), Set.of(), policy, control));
    }
}
