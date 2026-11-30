package com.hospitalscheduler.optimization;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;
import java.util.OptionalInt;

import static com.hospitalscheduler.optimization.StoppingPolicy.StopReason.ITERATION_LIMIT;
import static com.hospitalscheduler.optimization.StoppingPolicy.StopReason.STAGNATION_LIMIT;
import static com.hospitalscheduler.optimization.StoppingPolicy.StopReason.TIME_LIMIT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StoppingPolicyTest {
    @Test
    void zeroTimeStopsBeforeTheFirstIterationAndTakesPrecedence() {
        var policy = new StoppingPolicy(0, Optional.of(Duration.ZERO), OptionalInt.of(0));

        assertEquals(Optional.of(TIME_LIMIT), policy.stopReason(0, 0, Duration.ZERO));
    }

    @Test
    void zeroIterationsStopsBeforeTheFirstIterationAndTakesPrecedenceOverStagnation() {
        var policy = new StoppingPolicy(0, Optional.empty(), OptionalInt.of(0));

        assertEquals(Optional.of(ITERATION_LIMIT), policy.stopReason(0, 0, Duration.ZERO));
    }

    @Test
    void zeroStagnationStopsBeforeTheFirstIteration() {
        var policy = new StoppingPolicy(10, Optional.empty(), OptionalInt.of(0));

        assertEquals(Optional.of(STAGNATION_LIMIT), policy.stopReason(0, 0, Duration.ZERO));
    }

    @Test
    void stopsExactlyAtTheIterationLimitWithOtherLimitsOmitted() {
        var policy = new StoppingPolicy(3, Optional.empty(), OptionalInt.empty());
        Duration elapsed = Duration.ofHours(1);

        assertTrue(policy.stopReason(2, 0, elapsed).isEmpty());
        assertEquals(Optional.of(ITERATION_LIMIT), policy.stopReason(3, 0, elapsed));
    }

    @Test
    void stopsExactlyAtTheActiveTimeLimit() {
        var policy = new StoppingPolicy(10, Optional.of(Duration.ofNanos(5)), OptionalInt.empty());

        assertTrue(policy.stopReason(0, 0, Duration.ofNanos(4)).isEmpty());
        assertEquals(Optional.of(TIME_LIMIT), policy.stopReason(0, 0, Duration.ofNanos(5)));
    }

    @Test
    void countsStagnationFromTheLastStrictImprovement() {
        var policy = new StoppingPolicy(10, Optional.empty(), OptionalInt.of(2));

        assertTrue(policy.stopReason(1, 0, Duration.ZERO).isEmpty());
        assertEquals(Optional.of(STAGNATION_LIMIT), policy.stopReason(2, 0, Duration.ZERO));

        // A strict improvement updates the index. A tie in the next iteration keeps it at two.
        assertTrue(policy.stopReason(2, 2, Duration.ZERO).isEmpty());
        assertTrue(policy.stopReason(3, 2, Duration.ZERO).isEmpty());
        assertEquals(Optional.of(STAGNATION_LIMIT), policy.stopReason(4, 2, Duration.ZERO));
    }

    @Test
    void rejectsNegativeLimits() {
        assertThrows(IllegalArgumentException.class,
                () -> new StoppingPolicy(-1, Optional.empty(), OptionalInt.empty()));
        assertThrows(IllegalArgumentException.class,
                () -> new StoppingPolicy(10, Optional.of(Duration.ofNanos(-1)), OptionalInt.empty()));
        assertThrows(IllegalArgumentException.class,
                () -> new StoppingPolicy(10, Optional.empty(), OptionalInt.of(-1)));
    }
}
