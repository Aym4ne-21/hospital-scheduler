package com.hospitalscheduler.service;

import com.hospitalscheduler.optimization.OptimizationResult;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/** Cooperative controls for one queued or active run. Pause acknowledgement is separate from request. */
public interface RunHandle {
    UUID id();
    CompletionStage<OptimizationResult> result();
    void pause();
    void resume();
    void cancel();
}
