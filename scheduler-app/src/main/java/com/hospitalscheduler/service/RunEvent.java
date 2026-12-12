package com.hospitalscheduler.service;

import com.hospitalscheduler.optimization.OptimizationProgress;
import java.util.Objects;
import java.util.UUID;

/** Manager correlation ID; optimizer-generated progress details remain unchanged. */
public record RunEvent(UUID runId, OptimizationProgress progress) {
    public RunEvent { Objects.requireNonNull(runId); Objects.requireNonNull(progress); }
}
