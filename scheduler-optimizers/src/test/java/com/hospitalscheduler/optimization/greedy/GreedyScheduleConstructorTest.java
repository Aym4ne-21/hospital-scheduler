package com.hospitalscheduler.optimization.greedy;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class GreedyScheduleConstructorTest {
    static final LocalDate MONDAY = LocalDate.of(2026, 11, 16);
    static final FitnessEvaluator FITNESS = new DefaultFitnessEvaluator();

    static TimeSlot slot(int startMinute, int endMinute) {
        return new TimeSlot(MONDAY.atStartOfDay().plusMinutes(startMinute),
                MONDAY.atStartOfDay().plusMinutes(endMinute));
    }

    static Doctor doctor(long id) {
        return new Doctor(id, "Doctor " + id, "Cardiology", List.of(slot(480, 720)), List.of());
    }

    static Room room(long id) { return new Room(id, "Room " + id, Set.of("ECG")); }

    static AppointmentRequest request(long id, int urgency) {
        return request(id, urgency, id, 30, List.of(slot(480, 720)));
    }

    static AppointmentRequest request(long id, int urgency, long patient, int duration, List<TimeSlot> windows) {
        return new AppointmentRequest(id, new Patient(patient, "Patient " + patient), "Cardiology",
                duration, urgency, windows, Set.of("ECG"));
    }

    static OptimizationProblem problem(AppointmentRequest... requests) {
        return new OptimizationProblem(List.of(doctor(1)), List.of(room(1)), List.of(requests));
    }

    static Appointment assignment(OptimizationProblem problem, long id, int start) {
        AppointmentRequest request = problem.getRequests().stream().filter(value -> value.getId() == id).findFirst().orElseThrow();
        return new Appointment(request, problem.getDoctors().get(0), problem.getRooms().get(0),
                slot(start, start + request.getDurationMinutes()));
    }

    static Appointment find(Schedule schedule, long id) {
        return schedule.getAppointments().stream().filter(value -> value.getRequest().getId() == id).findFirst().orElseThrow();
    }

    static GreedyScheduleConstructor constructor() { return new GreedyScheduleConstructor(MONDAY); }

    @Test
    void urgencyThenRequestIdControlsPlacement() {
        OptimizationProblem problem = problem(request(3, 1), request(2, 5), request(1, 5));
        Schedule schedule = constructor().construct(problem, FITNESS);
        assertEquals(slot(480, 510).getStart(), find(schedule, 1).getTimeSlot().getStart());
        assertEquals(slot(510, 540).getStart(), find(schedule, 2).getTimeSlot().getStart());
        assertEquals(slot(540, 570).getStart(), find(schedule, 3).getTimeSlot().getStart());
        assertEquals(0, FITNESS.evaluate(problem, schedule).hardViolations());
    }

    @Test
    void chronologicalSearchPrecedesDoctorAndRoomOrdering() {
        Doctor late = new Doctor(1, "Late", "Cardiology", List.of(slot(540, 720)), List.of());
        OptimizationProblem problem = new OptimizationProblem(List.of(doctor(2), late),
                List.of(room(2), room(1)), List.of(request(1, 1)));
        Appointment result = find(constructor().construct(problem, FITNESS), 1);
        assertEquals(2, result.getDoctor().getId());
        assertEquals(1, result.getRoom().getId());
        assertEquals(slot(480, 510).getStart(), result.getTimeSlot().getStart());
    }

    @Test
    void resourceTiesUseAscendingIdsAndAllowParallelAppointments() {
        OptimizationProblem problem = new OptimizationProblem(List.of(doctor(2), doctor(1)),
                List.of(room(2), room(1)), List.of(request(2, 1), request(1, 1)));
        Schedule schedule = constructor().construct(problem, FITNESS);
        assertEquals(1, find(schedule, 1).getDoctor().getId());
        assertEquals(1, find(schedule, 1).getRoom().getId());
        assertEquals(2, find(schedule, 2).getDoctor().getId());
        assertEquals(2, find(schedule, 2).getRoom().getId());
        assertEquals(find(schedule, 1).getTimeSlot().getStart(), find(schedule, 2).getTimeSlot().getStart());
        assertEquals(0, FITNESS.evaluate(problem, schedule).hardViolations());
    }

    @Test
    void specialtyEquipmentPatientWindowsBreaksAndAbsencesAreRespected() {
        Doctor wrong = new Doctor(1, "Other", "Neurology", List.of(slot(480, 720)), List.of());
        Doctor eligible = new Doctor(2, "Eligible", "Cardiology", List.of(slot(480, 720)),
                List.of(slot(480, 510), slot(540, 570)));
        AppointmentRequest request = request(1, 1, 1, 45, List.of(slot(495, 660)));
        OptimizationProblem problem = new OptimizationProblem(List.of(wrong, eligible),
                List.of(new Room(1, "Empty", Set.of()), room(2)), List.of(request));
        Appointment result = find(constructor().construct(problem, FITNESS), 1);
        assertEquals(2, result.getDoctor().getId());
        assertEquals(2, result.getRoom().getId());
        assertEquals(slot(570, 615).getStart(), result.getTimeSlot().getStart());
        assertEquals(slot(570, 615).getEnd(), result.getTimeSlot().getEnd());
        assertEquals(0, FITNESS.evaluate(problem, new Schedule(List.of(result))).hardViolations());
    }

    @Test
    void samePatientCannotOverlapOnDifferentResources() {
        OptimizationProblem problem = new OptimizationProblem(List.of(doctor(1), doctor(2)), List.of(room(1), room(2)),
                List.of(request(1, 2, 7, 30, List.of(slot(480, 720))), request(2, 1, 7, 30, List.of(slot(480, 720)))));
        Schedule schedule = constructor().construct(problem, FITNESS);
        assertEquals(find(schedule, 1).getTimeSlot().getEnd(), find(schedule, 2).getTimeSlot().getStart());
        assertEquals(0, FITNESS.evaluate(problem, schedule).hardViolations());
    }

    @Test
    void roomCollisionBlocksOtherwiseFreeDoctor() {
        OptimizationProblem problem = new OptimizationProblem(List.of(doctor(1), doctor(2)), List.of(room(1)),
                List.of(request(1, 2), request(2, 1)));
        Schedule schedule = constructor().construct(problem, FITNESS);
        assertEquals(find(schedule, 1).getTimeSlot().getEnd(), find(schedule, 2).getTimeSlot().getStart());
    }

    @Test
    void durationMustFitWithinOneWindowAndMayEndAtItsBoundary() {
        OptimizationProblem problem = problem(request(1, 1, 1, 45, List.of(slot(480, 510), slot(525, 570))));
        Appointment result = find(constructor().construct(problem, FITNESS), 1);
        assertEquals(slot(525, 570).getStart(), result.getTimeSlot().getStart());
        assertEquals(slot(525, 570).getEnd(), result.getTimeSlot().getEnd());
    }

    @Test
    void locksArePreloadedRegardlessOfUrgencyAndPreservedByIdentity() {
        OptimizationProblem problem = problem(request(1, 5), request(2, 1));
        Appointment locked = assignment(problem, 2, 480);
        Schedule result = constructor().construct(problem, FITNESS, List.of(locked));
        assertSame(locked, find(result, 2));
        assertEquals(locked.getTimeSlot().getEnd(), find(result, 1).getTimeSlot().getStart());
    }

    @Test
    void conflictingLocksRemainCompleteAndDiagnosed() {
        OptimizationProblem problem = problem(request(1, 1), request(2, 1));
        Appointment first = assignment(problem, 1, 480);
        Appointment second = assignment(problem, 2, 480);
        Schedule result = constructor().construct(problem, FITNESS, List.of(first, second));
        assertSame(first, find(result, 1));
        assertSame(second, find(result, 2));
        assertTrue(ScheduleCompletenessValidator.isComplete(problem, result));
        assertEquals(2, FITNESS.evaluate(problem, result).hardViolations());
        assertEquals(2, FITNESS.evaluate(problem, result).violationDetails().stream().mapToInt(FitnessBreakdown.ViolationDetail::count).sum());
    }

    @Test
    void infeasibleFallbackHasBoundedEvaluationCountAndPrefersCompatibleResources() {
        List<Doctor> doctors = new ArrayList<>();
        List<Room> rooms = new ArrayList<>();
        for (int id = 20; id > 0; id--) {
            doctors.add(new Doctor(id, "Doctor", id == 20 ? "Cardiology" : "Other", List.of(), List.of()));
            rooms.add(new Room(id, "Room", id == 20 ? Set.of("ECG") : Set.of()));
        }
        OptimizationProblem problem = new OptimizationProblem(doctors, rooms,
                List.of(request(1, 1, 1, 30, List.of())));
        AtomicInteger evaluations = new AtomicInteger();
        Schedule result = constructor().construct(problem, (p, s) -> {
            evaluations.incrementAndGet();
            assertTrue(ScheduleCompletenessValidator.isComplete(p, s));
            return FITNESS.evaluate(p, s);
        });
        assertTrue(evaluations.get() >= 1 && evaluations.get() <= 3);
        assertEquals(20, find(result, 1).getDoctor().getId());
        assertEquals(20, find(result, 1).getRoom().getId());
        assertEquals(2, FITNESS.evaluate(problem, result).hardViolations());
    }

    @Test
    void fallbackPreservesExactDurationAndHorizonWhenNoFreeSlotExists() {
        AppointmentRequest first = request(1, 5, 1, 30, List.of(slot(480, 510)));
        AppointmentRequest second = request(2, 1, 2, 30, List.of(slot(480, 510)));
        OptimizationProblem problem = problem(first, second);
        Schedule result = constructor().construct(problem, FITNESS);
        assertTrue(ScheduleCompletenessValidator.isComplete(problem, result));
        assertEquals(2, FITNESS.evaluate(problem, result).hardViolations());
        for (Appointment appointment : result.getAppointments()) {
            assertEquals(appointment.getTimeSlot().getStart().plusMinutes(30), appointment.getTimeSlot().getEnd());
            assertFalse(appointment.getTimeSlot().getStart().isBefore(MONDAY.atStartOfDay()));
            assertFalse(appointment.getTimeSlot().getEnd().isAfter(MONDAY.plusWeeks(1).atStartOfDay()));
        }
    }

    @Test
    void windowsMayExtendBeyondWeekButAssignmentsCannot() {
        TimeSlot spanning = slot(-60, 7 * 24 * 60 + 60);
        Doctor doctor = new Doctor(1, "Doctor", "Cardiology", List.of(spanning), List.of());
        OptimizationProblem problem = new OptimizationProblem(List.of(doctor), List.of(room(1)),
                List.of(request(1, 1, 1, 30, List.of(spanning))));
        Appointment result = find(constructor().construct(problem, FITNESS), 1);
        assertEquals(MONDAY.atStartOfDay(), result.getTimeSlot().getStart());
        assertEquals(0, FITNESS.evaluate(problem, new Schedule(List.of(result))).hardViolations());
    }

    @Test
    void emptyProblemNeedsNoResourcesOrEvaluations() {
        AtomicInteger count = new AtomicInteger();
        Schedule result = constructor().construct(new OptimizationProblem(List.of(), List.of(), List.of()), (p, s) -> {
            count.incrementAndGet();
            return FITNESS.evaluate(p, s);
        });
        assertTrue(result.getAppointments().isEmpty());
        assertEquals(0, count.get());
    }

    @Test
    void shuffledInputsProduceIdenticalCanonicalAssignments() {
        List<AppointmentRequest> requests = List.of(request(3, 1), request(1, 5), request(2, 5));
        OptimizationProblem first = new OptimizationProblem(List.of(doctor(2), doctor(1)), List.of(room(2), room(1)), requests);
        OptimizationProblem second = new OptimizationProblem(List.of(doctor(1), doctor(2)), List.of(room(1), room(2)),
                List.of(requests.get(2), requests.get(0), requests.get(1)));
        assertEquals(CanonicalScheduleSerializer.serialize(constructor().construct(first, FITNESS)),
                CanonicalScheduleSerializer.serialize(constructor().construct(second, FITNESS)));
    }

    @Test
    void generatedSeedCanBeUsedByMandatoryInitialScheduleContract() {
        OptimizationProblem problem = problem(request(1, 1));
        Schedule seed = constructor().construct(problem, FITNESS);
        OptimizationRequest request = GreedyOptimizerTest.runRequest(problem, seed, FITNESS, 1, new RunControl(), Set.of());
        assertSame(seed, request.initialSchedule());
    }

    @Test
    void rejectsInvalidWeekDurationAndGridWithoutRounding() {
        assertThrows(IllegalArgumentException.class, () -> new GreedyScheduleConstructor(MONDAY.plusDays(1)));
        for (int duration : new int[] {0, -15, 20, 10095}) {
            assertThrows(IllegalArgumentException.class, () -> constructor().construct(
                    problem(request(1, 1, 1, duration, List.of(slot(480, 720)))), FITNESS));
        }
        assertThrows(IllegalArgumentException.class, () -> constructor().construct(
                problem(request(1, 1, 1, 30, List.of(slot(481, 720)))), FITNESS));
        TimeSlot seconds = new TimeSlot(MONDAY.atTime(8, 0, 1), MONDAY.atTime(12, 0));
        assertThrows(IllegalArgumentException.class, () -> constructor().construct(
                problem(request(1, 1, 1, 30, List.of(seconds))), FITNESS));
        Doctor malformed = new Doctor(1, "Doctor", "Cardiology", List.of(slot(480, 720)), List.of(slot(501, 510)));
        assertThrows(IllegalArgumentException.class, () -> constructor().construct(
                new OptimizationProblem(List.of(malformed), List.of(room(1)), List.of(request(1, 1))), FITNESS));
    }

    @Test
    void rejectsUnknownDuplicateAndOutOfWeekLocks() {
        OptimizationProblem problem = problem(request(1, 1));
        Appointment lock = assignment(problem, 1, 480);
        assertThrows(IllegalArgumentException.class, () -> constructor().construct(problem, FITNESS, List.of(lock, lock)));
        Appointment outside = new Appointment(lock.getRequest(), lock.getDoctor(), lock.getRoom(), slot(-30, 0));
        assertThrows(IllegalArgumentException.class, () -> constructor().construct(problem, FITNESS, List.of(outside)));
        Appointment unknown = new Appointment(request(2, 1), lock.getDoctor(), lock.getRoom(), slot(480, 510));
        assertThrows(IllegalArgumentException.class, () -> constructor().construct(problem, FITNESS, List.of(unknown)));
    }

    @Test
    void rejectsInconsistentSameIdReferencesAndIncorrectDuration() {
        OptimizationProblem problem = problem(request(1, 1));
        Appointment original = assignment(problem, 1, 480);
        Appointment wrongDuration = new Appointment(original.getRequest(), original.getDoctor(), original.getRoom(), slot(480, 525));
        assertThrows(IllegalArgumentException.class, () -> constructor().validateSeed(problem, new Schedule(List.of(wrongDuration))));
        Doctor impostor = new Doctor(1, "Same ID", "Other", List.of(slot(480, 720)), List.of());
        Appointment inconsistent = new Appointment(original.getRequest(), impostor, original.getRoom(), original.getTimeSlot());
        assertThrows(IllegalArgumentException.class, () -> constructor().validateSeed(problem, new Schedule(List.of(inconsistent))));
        Appointment wrongRequest = new Appointment(request(1, 5), original.getDoctor(), original.getRoom(), original.getTimeSlot());
        assertThrows(IllegalArgumentException.class, () -> constructor().validateSeed(problem, new Schedule(List.of(wrongRequest))));
    }

    @Test
    void acceptsEquivalentReferencesWithReorderedWindows() {
        Doctor original = new Doctor(1, "Doctor", "Cardiology", List.of(slot(480, 600), slot(660, 720)), List.of());
        Doctor equivalent = new Doctor(1, "Other display name", "Cardiology", List.of(slot(660, 720), slot(480, 600)), List.of());
        OptimizationProblem problem = new OptimizationProblem(List.of(original), List.of(room(1)), List.of(request(1, 1)));
        Appointment lock = new Appointment(request(1, 1), equivalent, room(1), slot(480, 510));
        Schedule result = constructor().construct(problem, FITNESS, List.of(lock));
        assertSame(lock, find(result, 1));
        assertEquals(0, FITNESS.evaluate(problem, result).hardViolations());
    }

    @Test
    void fullWeekDurationFitsExactlyAndMissingResourcesAreRejected() {
        OptimizationProblem problem = problem(request(1, 1, 1, 7 * 24 * 60, List.of()));
        Appointment result = find(constructor().construct(problem, FITNESS), 1);
        assertEquals(MONDAY.atStartOfDay(), result.getTimeSlot().getStart());
        assertEquals(MONDAY.plusWeeks(1).atStartOfDay(), result.getTimeSlot().getEnd());
        assertThrows(IllegalArgumentException.class, () -> constructor().construct(
                new OptimizationProblem(List.of(), List.of(room(1)), List.of(request(1, 1))), FITNESS));
        assertThrows(IllegalArgumentException.class, () -> constructor().construct(
                new OptimizationProblem(List.of(doctor(1)), List.of(), List.of(request(1, 1))), FITNESS));
    }
}
