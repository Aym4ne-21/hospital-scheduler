package com.hospitalscheduler.service;

import com.hospitalscheduler.optimization.*;
import java.util.function.Consumer;
import java.util.function.Function;

/** Contract for a bounded worker/queue implementation supplied by application orchestration. */
public interface RunManager extends AutoCloseable {
    RunHandle submit(Optimizer optimizer, Function<RunControl, OptimizationRequest> requestFactory,
                     Consumer<RunEvent> listener);
    @Override void close();
}
