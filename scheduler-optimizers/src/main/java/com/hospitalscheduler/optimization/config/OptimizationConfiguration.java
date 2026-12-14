package com.hospitalscheduler.optimization.config;

import com.hospitalscheduler.optimization.OptimizationParameters;
import com.hospitalscheduler.optimization.StoppingPolicy;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/** Effective schema-v1 settings for the currently implemented engines. */
public record OptimizationConfiguration(String algorithmId, long seed, int maxIterations,
        Optional<Duration> maxActiveTime, OptionalInt maxStagnantIterations,
        Weights weights, String initialization, String engineConfigJson, Optional<StabilityObjective> stability) {
    public OptimizationConfiguration(String algorithmId, long seed, int maxIterations, Optional<Duration> maxActiveTime,
            OptionalInt maxStagnantIterations, Weights weights, String initialization, String engineConfigJson) {
        this(algorithmId, seed, maxIterations, maxActiveTime, maxStagnantIterations, weights, initialization, engineConfigJson, Optional.empty());
    }
    public OptimizationConfiguration(String algorithmId, long seed, int maxIterations, Optional<Duration> maxActiveTime,
            OptionalInt maxStagnantIterations, Weights weights, String initialization) {
        this(algorithmId, seed, maxIterations, maxActiveTime, maxStagnantIterations, weights, initialization, "{}");
    }
    public OptimizationConfiguration {
        if (!Set.of("greedy.v1", "bb.v1", "ga.v1", "hc.v1", "tabu.v1", "sa.v1", "memetic.v1").contains(Objects.requireNonNull(algorithmId)))
            throw new IllegalArgumentException("Unsupported algorithm: " + algorithmId);
        stability = Objects.requireNonNull(stability);
        if (stability.isPresent() && stability.get().type().equals("stability-integer.v1") && !Set.of("greedy.v1", "bb.v1", "ga.v1").contains(algorithmId))
            throw new IllegalArgumentException("Stability is not verified for this algorithm: " + algorithmId);
        if (stability.isPresent() && stability.get().type().equals("stability-integer.v1"))
            com.hospitalscheduler.optimization.common.IntegerStabilityEvaluator.validateWeights(weights);
        engineConfigJson = new OptimizationConfigurationCodec().engineConfig(algorithmId, engineConfigJson);
        Objects.requireNonNull(maxActiveTime); Objects.requireNonNull(maxStagnantIterations); Objects.requireNonNull(weights);
        if (!Set.of("structural-seed.v1", "saved-schedule.v1").contains(Objects.requireNonNull(initialization)))
            throw new IllegalArgumentException("Unsupported initialization policy");
        new StoppingPolicy(maxIterations, maxActiveTime, maxStagnantIterations);
        try { if (maxActiveTime.isPresent()) maxActiveTime.get().toNanos(); }
        catch (ArithmeticException overflow) { throw new IllegalArgumentException("Active-time limit exceeds nanosecond range", overflow); }
    }
    public record Weights(double waiting, double idle, double load) {
        public Weights {
            if (!Double.isFinite(waiting) || !Double.isFinite(idle) || !Double.isFinite(load)
                    || waiting < 0 || idle < 0 || load < 0) throw new IllegalArgumentException("Weights must be finite and nonnegative");
            waiting = waiting == 0 ? 0 : waiting; idle = idle == 0 ? 0 : idle; load = load == 0 ? 0 : load;
        }
    }
    public OptimizationParameters parameters() { return new OptimizationParameters(seed, maxIterations); }
    public StoppingPolicy stoppingPolicy() { return new StoppingPolicy(maxIterations, maxActiveTime, maxStagnantIterations); }
}
