package com.hospitalscheduler.service;

import com.hospitalscheduler.optimization.OptimizationProgress;
import com.hospitalscheduler.optimization.OptimizationRequest;
import com.hospitalscheduler.optimization.OptimizationResult;
import com.hospitalscheduler.optimization.Optimizer;
import com.hospitalscheduler.optimization.ProgressListener;
import com.hospitalscheduler.optimization.RunControl;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Implémentation locale du contrat RunManager (pool borné de threads en arrière-plan).
 * Permet de lancer un ou plusieurs algorithmes d'optimisation en parallèle sans bloquer JavaFX,
 * tout en supportant Pause, Reprise et Arrêt coopératifs via RunControl.
 */
public final class LocalRunManager implements RunManager {

    private final ExecutorService executor;

    public LocalRunManager() {
        this(2);
    }

    public LocalRunManager(int maxParallelRuns) {
        int threads = Math.max(1, maxParallelRuns);
        this.executor = Executors.newFixedThreadPool(threads, new ThreadFactory() {
            private int counter = 1;

            @Override
            public synchronized Thread newThread(Runnable r) {
                Thread t = new Thread(r, "optimizer-worker-" + (counter++));
                t.setDaemon(true);
                return t;
            }
        });
    }

    // [NOTE] Soumet un algorithme au pool de threads, renvoie un RunHandle (pause/resume/cancel) et publie des RunEvent.
    @Override
    public RunHandle submit(
            Optimizer optimizer,
            Function<RunControl, OptimizationRequest> requestFactory,
            Consumer<RunEvent> listener) {

        Objects.requireNonNull(optimizer, "optimizer");
        Objects.requireNonNull(requestFactory, "requestFactory");

        final UUID runId = UUID.randomUUID();
        final RunControl control = new RunControl();
        final CompletableFuture<OptimizationResult> future = new CompletableFuture<>();

        executor.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    OptimizationRequest request = requestFactory.apply(control);
                    ProgressListener progressListener = new ProgressListener() {
                        @Override
                        public void onProgress(OptimizationProgress progress) {
                            if (listener != null && progress != null) {
                                listener.accept(new RunEvent(runId, progress));
                            }
                        }
                    };
                    OptimizationResult result = optimizer.optimize(request, progressListener);
                    future.complete(result);
                } catch (Throwable ex) {
                    future.completeExceptionally(ex);
                }
            }
        });

        return new RunHandle() {
            @Override
            public UUID id() {
                return runId;
            }

            @Override
            public CompletionStage<OptimizationResult> result() {
                return future;
            }

            @Override
            public void pause() {
                control.pause();
            }

            @Override
            public void resume() {
                control.resume();
            }

            @Override
            public void cancel() {
                control.cancel();
            }
        };
    }

    // [NOTE] Arrête proprement le pool de threads lors de la fermeture de l'application.
    @Override
    public void close() {
        executor.shutdownNow();
    }
}
