package com.hospitalscheduler.optimization.greedy;

import com.hospitalscheduler.model.*;
import com.hospitalscheduler.optimization.*;
import org.junit.jupiter.api.Test;
import java.util.List;
import static com.hospitalscheduler.optimization.greedy.GreedyScheduleConstructorTest.*;
import static org.junit.jupiter.api.Assertions.*;

class GreedySeedTest {
    @Test void seedIsCompleteDeterministicAndKeepsOriginalLock() {
        OptimizationProblem p = problem(request(2, 1), request(1, 5));
        Appointment lock = assignment(p, 2, 600);
        Schedule first = constructor().createSeed(p, List.of(lock));
        Schedule second = constructor().createSeed(p, List.of(lock));
        assertTrue(ScheduleCompletenessValidator.isComplete(p, first));
        assertSame(lock, find(first, 2));
        assertEquals(CanonicalScheduleSerializer.serialize(first), CanonicalScheduleSerializer.serialize(second));
        assertThrows(IllegalArgumentException.class, () -> constructor().createSeed(p, List.of(lock, lock)));
    }
    @Test void emptySeedAndConflictingLocksNeedNoEvaluator() {
        assertTrue(constructor().createSeed(new OptimizationProblem(List.of(), List.of(), List.of()), List.of()).getAppointments().isEmpty());
        OptimizationProblem p = problem(request(1, 1), request(2, 1));
        Appointment a = assignment(p, 1, 480), b = assignment(p, 2, 480);
        Schedule seed = constructor().createSeed(p, List.of(a, b));
        assertSame(a, find(seed, 1)); assertSame(b, find(seed, 2));
        assertTrue(FITNESS.evaluate(p, seed).hardViolations() > 0);
    }
}
