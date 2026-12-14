package com.hospitalscheduler.optimization;

/** Solution status, independent of why execution stopped. */
public enum OptimizationStatus {
    FEASIBLE,
    NO_FEASIBLE_SOLUTION_FOUND,
    OPTIMAL,
    INFEASIBLE
}
