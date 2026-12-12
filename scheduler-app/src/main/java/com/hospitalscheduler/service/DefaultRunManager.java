package com.hospitalscheduler.service;

import com.hospitalscheduler.optimization.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;

/** Bounded, JavaFX-independent execution with cooperative controls and explicit rejection. */
public final class DefaultRunManager implements RunManager {
    private final ThreadPoolExecutor executor;
    private final Set<ManagedRun> runs = ConcurrentHashMap.newKeySet();
    private final Object lifecycle = new Object();
    private final long shutdownNanos;
    private final ThreadLocal<Boolean> worker = ThreadLocal.withInitial(() -> false);
    private boolean closed;

    public DefaultRunManager(int workerCount, int queueCapacity) { this(workerCount, queueCapacity, Duration.ofSeconds(5)); }

    public DefaultRunManager(int workerCount, int queueCapacity, Duration shutdownTimeout) {
        if (workerCount < 1 || queueCapacity < 0 || Objects.requireNonNull(shutdownTimeout).isNegative())
            throw new IllegalArgumentException("Positive workers, nonnegative queue and shutdown timeout required");
        try { shutdownNanos = shutdownTimeout.toNanos(); }
        catch (ArithmeticException invalid) { throw new IllegalArgumentException("Shutdown timeout exceeds nanosecond range", invalid); }
        AtomicInteger number = new AtomicInteger(); String prefix = "hospital-optimizer-" + UUID.randomUUID() + "-";
        BlockingQueue<Runnable> queue = queueCapacity == 0 ? new SynchronousQueue<>() : new ArrayBlockingQueue<>(queueCapacity);
        executor = new ThreadPoolExecutor(workerCount, workerCount, 0, TimeUnit.NANOSECONDS, queue, task -> {
            Thread thread = new Thread(task, prefix + number.incrementAndGet());
            // Uncooperative external engine code must not prevent application exit after bounded close.
            thread.setDaemon(true); return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    }

    @Override public RunHandle submit(Optimizer optimizer, Function<RunControl, OptimizationRequest> requestFactory,
                                      Consumer<RunEvent> listener) {
        Objects.requireNonNull(optimizer); Objects.requireNonNull(requestFactory); Objects.requireNonNull(listener);
        synchronized (lifecycle) {
            if (closed) throw new RejectedExecutionException("Run manager is closed");
            ManagedRun run = new ManagedRun(optimizer, requestFactory, listener); runs.add(run);
            try { executor.execute(run); }
            catch (RejectedExecutionException rejected) { runs.remove(run); throw rejected; }
            return run;
        }
    }

    @Override public void close() {
        List<ManagedRun> pending;
        synchronized (lifecycle) {
            if (closed) return;
            closed = true; pending = List.copyOf(runs); executor.shutdown();
        }
        pending.forEach(ManagedRun::cancel);
        boolean terminated = false;
        try {
            if (!worker.get()) terminated = executor.awaitTermination(shutdownNanos, TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        finally {
            if (!terminated) {
                executor.shutdownNow();
                runs.forEach(ManagedRun::forceClosed);
            }
        }
    }

    private final class ManagedRun implements Runnable, RunHandle {
        private final UUID id = UUID.randomUUID();
        private final Optimizer optimizer;
        private final Function<RunControl, OptimizationRequest> factory;
        private final Consumer<RunEvent> listener;
        private final CompletableFuture<OptimizationResult> completion = new CompletableFuture<>();
        private final CompletionStage<OptimizationResult> readOnly = completion.minimalCompletionStage();
        private RunControl control;
        private boolean started;
        private boolean pauseRequested;
        private boolean cancelledBeforeStart;

        ManagedRun(Optimizer optimizer, Function<RunControl, OptimizationRequest> factory, Consumer<RunEvent> listener) {
            this.optimizer = optimizer; this.factory = factory; this.listener = listener;
        }
        @Override public UUID id() { return id; }
        @Override public CompletionStage<OptimizationResult> result() { return readOnly; }
        @Override public synchronized void pause() {
            if (completion.isDone()) return;
            pauseRequested = true; if (control != null) control.pause();
        }
        @Override public synchronized void resume() {
            if (completion.isDone()) return;
            pauseRequested = false; if (control != null) control.resume();
        }
        @Override public void cancel() {
            boolean queued;
            synchronized (this) {
                if (completion.isDone()) return;
                queued = !started;
                if (queued) cancelledBeforeStart = true;
                else control.cancel();
            }
            if (queued) {
                executor.remove(this); runs.remove(this);
                completion.completeExceptionally(new CancellationException("Run cancelled before execution"));
            }
        }
        void forceClosed() {
            cancel();
            completion.completeExceptionally(new CancellationException("Run manager closed before engine terminated"));
        }
        @Override public void run() {
            synchronized (this) {
                if (cancelledBeforeStart || completion.isDone()) return;
                started = true; control = new RunControl();
                if (pauseRequested) control.pause();
            }
            worker.set(true);
            try {
                OptimizationRequest request = Objects.requireNonNull(factory.apply(control));
                if (request.runControl() != control) throw new IllegalArgumentException("Request factory must use the supplied worker control");
                OptimizationResult result = Objects.requireNonNull(optimizer.optimize(request, progress -> {
                    if (!completion.isDone()) listener.accept(new RunEvent(id, progress));
                }));
                completion.complete(result);
            } catch (Throwable failure) {
                completion.completeExceptionally(failure);
                if (failure instanceof Error error) throw error;
            } finally {
                runs.remove(this); worker.remove();
            }
        }
    }
}
