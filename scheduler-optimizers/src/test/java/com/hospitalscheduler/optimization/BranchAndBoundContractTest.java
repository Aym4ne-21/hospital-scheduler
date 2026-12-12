package com.hospitalscheduler.optimization;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertThrows;

/** Shared optimizer checks; lock preservation is replaced by explicit rejection. */
class BranchAndBoundContractTest extends AbstractOptimizerContractTest {
    @Override
    protected Optimizer createOptimizer() {
        return new BranchAndBoundOptimizer(LocalDate.of(2026, 11, 16));
    }

    @Override
    @Test
    @DisplayName("Rejects locked requests because branch-and-bound searches unrestricted domains")
    protected void preservesLockedAppointmentsFromInitialSchedule() {
        assertThrows(IllegalArgumentException.class, () -> createOptimizer().optimize(
                buildRequest(42, 10, Set.of(1L)), progress -> { }));
    }
}
