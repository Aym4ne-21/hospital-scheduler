package com.hospitalscheduler.service;

import com.hospitalscheduler.optimization.*;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import static com.hospitalscheduler.service.ServiceFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class DefaultRunManagerTest {
    private Optimizer optimizer(BiFunction<OptimizationRequest, ProgressListener, OptimizationResult> body) {
        return new Optimizer() {
            @Override public String getName() { return "Controlled test optimizer"; }
            @Override public OptimizationResult optimize(OptimizationRequest r, ProgressListener l) { return body.apply(r, l); }
        };
    }
    private static void await(CountDownLatch latch) {
        try { if (!latch.await(3, TimeUnit.SECONDS)) throw new AssertionError("Timed out waiting for worker"); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new AssertionError(interrupted); }
    }
    @Test void twoRunsHaveIndependentControlsIdsAndProgress() throws Exception {
        CountDownLatch started = new CountDownLatch(2), release = new CountDownLatch(1);
        List<RunControl> controls = new CopyOnWriteArrayList<>(); List<RunEvent> events = new CopyOnWriteArrayList<>();
        Optimizer engine = optimizer((r,l) -> {
            controls.add(r.runControl()); started.countDown(); await(release);
            l.onProgress(new OptimizationProgress(0, new FitnessBreakdown(1, 0)));
            try { return result(r, r.runControl().checkpoint() ? StoppingPolicy.StopReason.COMPLETED : StoppingPolicy.StopReason.CANCELLED); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return result(r, StoppingPolicy.StopReason.INTERRUPTED); }
        });
        try (var manager = new DefaultRunManager(2, 2)) {
            RunHandle a = manager.submit(engine, ServiceFixtures::request, events::add);
            RunHandle b = manager.submit(engine, ServiceFixtures::request, events::add);
            await(started); a.cancel(); release.countDown();
            assertEquals(StoppingPolicy.StopReason.CANCELLED, a.result().toCompletableFuture().get(3, TimeUnit.SECONDS).stopReason());
            assertEquals(StoppingPolicy.StopReason.COMPLETED, b.result().toCompletableFuture().get(3, TimeUnit.SECONDS).stopReason());
            assertNotEquals(a.id(), b.id()); assertNotSame(controls.get(0), controls.get(1));
            assertEquals(Set.of(a.id(), b.id()), new HashSet<>(events.stream().map(RunEvent::runId).toList()));
        } finally { release.countDown(); }
    }
    @Test void queuedCancellationDoesNotInvokeFactoryAndReleasesQueueCapacity() throws Exception {
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger factories = new AtomicInteger();
        Optimizer blocker = optimizer((r,l) -> { started.countDown(); await(release); return result(r, StoppingPolicy.StopReason.COMPLETED); });
        try (var manager = new DefaultRunManager(1, 1)) {
            RunHandle active = manager.submit(blocker, ServiceFixtures::request, e -> { }); await(started);
            RunHandle queued = manager.submit(blocker, c -> { factories.incrementAndGet(); return request(c); }, e -> { });
            assertThrows(RejectedExecutionException.class, () -> manager.submit(blocker, ServiceFixtures::request, e -> { }));
            queued.cancel(); assertCancelled(queued);
            assertEquals(0, factories.get());
            RunHandle replacement = manager.submit(optimizer((r,l) -> result(r, StoppingPolicy.StopReason.COMPLETED)), ServiceFixtures::request, e -> { });
            release.countDown(); active.result().toCompletableFuture().get(3, TimeUnit.SECONDS);
            replacement.result().toCompletableFuture().get(3, TimeUnit.SECONDS);
        } finally { release.countDown(); }
    }
    @Test void pauseIntentSurvivesQueuingAndResumeAllowsWork() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1), release = new CountDownLatch(1), secondStarted = new CountDownLatch(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        Optimizer blocked = optimizer((r,l) -> { firstStarted.countDown(); await(release); return result(r, StoppingPolicy.StopReason.COMPLETED); });
        Optimizer paused = optimizer((r,l) -> {
            worker.set(Thread.currentThread()); secondStarted.countDown();
            try { r.runControl().checkpoint(); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            return result(r, StoppingPolicy.StopReason.COMPLETED);
        });
        try (var manager = new DefaultRunManager(1, 1)) {
            manager.submit(blocked, ServiceFixtures::request, e -> { }); await(firstStarted);
            RunHandle handle = manager.submit(paused, ServiceFixtures::request, e -> { }); handle.pause(); release.countDown(); await(secondStarted);
            assertThrows(TimeoutException.class, () -> handle.result().toCompletableFuture().get(50, TimeUnit.MILLISECONDS));
            handle.resume(); handle.result().toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertNotNull(worker.get());
        } finally { release.countDown(); }
    }
    @Test void factoryOptimizerAndListenerFailuresAreObservable() throws Exception {
        try (var manager = new DefaultRunManager(1, 2)) {
            Optimizer simple = optimizer((r,l) -> { l.onProgress(new OptimizationProgress(0, new FitnessBreakdown(0, 0))); return result(r, StoppingPolicy.StopReason.COMPLETED); });
            RuntimeException failure = new IllegalStateException("test failure");
            RunHandle factory = manager.submit(simple, c -> { throw failure; }, e -> { });
            assertSame(failure, assertThrows(ExecutionException.class, () -> factory.result().toCompletableFuture().get(3, TimeUnit.SECONDS)).getCause());
            RunHandle engine = manager.submit(optimizer((r,l) -> { throw failure; }), ServiceFixtures::request, e -> { });
            assertSame(failure, assertThrows(ExecutionException.class, () -> engine.result().toCompletableFuture().get(3, TimeUnit.SECONDS)).getCause());
            RunHandle listener = manager.submit(simple, ServiceFixtures::request, e -> { throw failure; });
            assertSame(failure, assertThrows(ExecutionException.class, () -> listener.result().toCompletableFuture().get(3, TimeUnit.SECONDS)).getCause());
            RunHandle wrongControl = manager.submit(simple, c -> request(new RunControl()), e -> { });
            assertInstanceOf(IllegalArgumentException.class, assertThrows(ExecutionException.class,
                    () -> wrongControl.result().toCompletableFuture().get(3, TimeUnit.SECONDS)).getCause());
        }
    }
    @Test void closeIsBoundedEvenForAnUncooperativeOptimizerAndCancelsQueuedRuns() {
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1), exited = new CountDownLatch(1);
        var manager = new DefaultRunManager(1, 1, Duration.ofMillis(100));
        Optimizer stubborn = optimizer((r,l) -> {
            started.countDown();
            try {
                boolean done = false;
                while (!done) { try { release.await(); done = true; } catch (InterruptedException ignored) { /* deliberate test of uncooperative code */ } }
                return result(r, StoppingPolicy.StopReason.COMPLETED);
            } finally { exited.countDown(); }
        });
        try {
            RunHandle active = manager.submit(stubborn, ServiceFixtures::request, e -> { }); await(started);
            RunHandle queued = manager.submit(stubborn, ServiceFixtures::request, e -> { });
            assertTimeout(Duration.ofSeconds(2), manager::close);
            assertCancelled(active);
            assertCancelled(queued);
            assertThrows(RejectedExecutionException.class, () -> manager.submit(stubborn, ServiceFixtures::request, e -> { }));
            manager.close();
        } finally { release.countDown(); await(exited); manager.close(); }
    }
    @Test void cancellingAPausedActiveRunUnblocksItAndRetainsItsResult() throws Exception {
        CountDownLatch ready = new CountDownLatch(1), proceed = new CountDownLatch(1);
        Optimizer cooperative = optimizer((r,l) -> {
            ready.countDown(); await(proceed);
            try { return result(r, r.runControl().checkpoint() ? StoppingPolicy.StopReason.COMPLETED : StoppingPolicy.StopReason.CANCELLED); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return result(r, StoppingPolicy.StopReason.INTERRUPTED); }
        });
        try (var manager = new DefaultRunManager(1, 1)) {
            RunHandle handle = manager.submit(cooperative, ServiceFixtures::request, e -> { }); await(ready);
            handle.pause(); proceed.countDown(); handle.cancel();
            assertEquals(StoppingPolicy.StopReason.CANCELLED, handle.result().toCompletableFuture().get(3, TimeUnit.SECONDS).stopReason());
        } finally { proceed.countDown(); }
    }
    @Test void completionViewCannotBeUsedToCompleteTheManagedRun() throws Exception {
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        Optimizer engine = optimizer((r,l) -> { started.countDown(); await(release); return result(r, StoppingPolicy.StopReason.COMPLETED); });
        try (var manager = new DefaultRunManager(1, 1)) {
            RunHandle handle = manager.submit(engine, ServiceFixtures::request, e -> { }); await(started);
            handle.result().toCompletableFuture().completeExceptionally(new IllegalStateException("external mutation"));
            assertFalse(handle.result().toCompletableFuture().isDone());
            release.countDown(); assertNotNull(handle.result().toCompletableFuture().get(3, TimeUnit.SECONDS));
        } finally { release.countDown(); }
    }
    private static void assertCancelled(RunHandle handle) {
        CompletionException failure = assertThrows(CompletionException.class, () -> handle.result().toCompletableFuture().join());
        assertInstanceOf(CancellationException.class, failure.getCause());
    }
}
