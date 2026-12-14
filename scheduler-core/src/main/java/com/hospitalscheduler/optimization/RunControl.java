package com.hospitalscheduler.optimization;

import java.time.Duration;
import java.util.Objects;
import java.util.function.LongSupplier;

public final class RunControl {
    private final LongSupplier nanoClock;
    private final long startNanos;

    private boolean pauseRequested;
    private boolean cancelled;
    private boolean waitingAtCheckpoint;
    private long pauseStartNanos;
    private long pausedNanos;

    public RunControl() {
        this(System::nanoTime);
    }

    /**
     * Timing starts at construction. Create the control at run start, before
     * algorithm-specific initialization. The clock supplies monotonic nanosecond readings.
     */
    public RunControl(LongSupplier nanoClock) {
        this.nanoClock = Objects.requireNonNull(nanoClock, "Clock is required");
        startNanos = nanoClock.getAsLong();
    }

    public synchronized void pause() {
        pauseRequested = true;
    }

    public synchronized void resume() {
        pauseRequested = false;
        notifyAll();
    }

    public synchronized void cancel() {
        cancelled = true;
        notifyAll();
    }

    /**
     * Waits while a pause is requested and returns false after cancellation.
     * Call from the run's worker before iterations and within expensive loops.
     */
    public synchronized boolean checkpoint() throws InterruptedException {
        if (pauseRequested && !cancelled) {
            pauseStartNanos = nanoClock.getAsLong();
            waitingAtCheckpoint = true;
            try {
                while (pauseRequested && !cancelled) {
                    wait();
                }
            } finally {
                pausedNanos += nanoClock.getAsLong() - pauseStartNanos;
                waitingAtCheckpoint = false;
            }
        }
        return !cancelled;
    }

    public Duration wallTime() {
        return Duration.ofNanos(nanoClock.getAsLong() - startNanos);
    }

    /**
     * Excludes time from entry to exit of each checkpoint wait, including an
     * ongoing wait. Work before the worker reaches a requested pause still counts.
     */
    public synchronized Duration activeTime() {
        long now = nanoClock.getAsLong();
        long ongoingPause = waitingAtCheckpoint ? now - pauseStartNanos : 0;
        return Duration.ofNanos(now - startNanos - pausedNanos - ongoingPause);
    }
}
