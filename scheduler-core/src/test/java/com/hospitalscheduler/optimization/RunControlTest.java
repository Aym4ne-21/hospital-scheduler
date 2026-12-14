package com.hospitalscheduler.optimization;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunControlTest {
    @Test
    void countsWorkBeforeCheckpointButExcludesTimeWaitingForResume() throws Exception {
        var clock = new CheckpointClock();
        var control = new RunControl(clock::read);
        var policy = new StoppingPolicy(10, Optional.of(Duration.ofNanos(20)), OptionalInt.empty());
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            clock.advance(5);
            control.pause();
            clock.advance(10);
            Future<Boolean> checkpoint = worker.submit(control::checkpoint);
            clock.awaitPauseStart();

            clock.advance(40);
            assertFalse(checkpoint.isDone());
            assertEquals(Duration.ofNanos(55), control.wallTime());
            assertEquals(Duration.ofNanos(15), control.activeTime());
            assertTrue(policy.stopReason(0, 0, control.activeTime()).isEmpty());

            control.resume();
            assertTrue(checkpoint.get(5, TimeUnit.SECONDS));
            clock.advance(5);
            assertEquals(Duration.ofNanos(60), control.wallTime());
            assertEquals(Duration.ofNanos(20), control.activeTime());
            assertEquals(Optional.of(StoppingPolicy.StopReason.TIME_LIMIT),
                    policy.stopReason(0, 0, control.activeTime()));
        } finally {
            control.cancel();
            worker.shutdownNow();
        }
    }

    @Test
    void cancellationBeforeCheckpointIsTerminalEvenAfterResume() throws InterruptedException {
        var control = new RunControl(() -> 0L);

        assertTrue(control.checkpoint());
        control.cancel();
        control.resume();
        assertFalse(control.checkpoint());
    }

    @Test
    void cancellationReleasesAPausedWorker() throws Exception {
        var clock = new CheckpointClock();
        var control = new RunControl(clock::read);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            control.pause();
            Future<Boolean> checkpoint = worker.submit(control::checkpoint);
            clock.awaitPauseStart();
            clock.advance(30);

            control.cancel();
            assertFalse(checkpoint.get(5, TimeUnit.SECONDS));
            assertEquals(Duration.ofNanos(30), control.wallTime());
            assertEquals(Duration.ZERO, control.activeTime());
        } finally {
            control.cancel();
            worker.shutdownNow();
        }
    }

    private static final class CheckpointClock {
        private final AtomicLong now = new AtomicLong(-100);
        private final AtomicInteger reads = new AtomicInteger();
        private final CountDownLatch pauseStarted = new CountDownLatch(1);

        long read() {
            long reading = now.get();
            // Construction reads first. In these tests the worker records pause entry second.
            if (reads.incrementAndGet() == 2) {
                pauseStarted.countDown();
            }
            return reading;
        }

        void advance(long nanos) {
            now.addAndGet(nanos);
        }

        void awaitPauseStart() throws InterruptedException {
            assertTrue(pauseStarted.await(5, TimeUnit.SECONDS), "Worker did not reach the paused checkpoint");
        }
    }
}
