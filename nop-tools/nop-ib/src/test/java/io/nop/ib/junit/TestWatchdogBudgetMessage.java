package io.nop.ib.junit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2699 D5 / T5e: the watchdog-timeout death reason must report the
 * actual adaptive per-class budget in effect, not the flat forkTimeoutMs.
 */
class TestWatchdogBudgetMessage {

    /** T5e: adaptive budget shown verbatim when it differs from the flat timeout. */
    @Test
    void showsActualAdaptiveBudget() {
        String msg = JUnitWorkerPool.watchdogTimeoutMessage(45_000L, "SomeProbe");
        assertTrue(msg.contains("45000ms"), "message must carry the adaptive budget: " + msg);
        assertTrue(msg.contains("SomeProbe"));
    }

    /** Flat timeout (no adaptive narrowing) still reports its own value. */
    @Test
    void flatBudgetReported() {
        String msg = JUnitWorkerPool.watchdogTimeoutMessage(300_000L, "OtherProbe");
        assertTrue(msg.contains("300000ms"));
    }
}
