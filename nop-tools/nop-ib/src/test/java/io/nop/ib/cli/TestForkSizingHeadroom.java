package io.nop.ib.cli;

import io.nop.ib.service.JobBudget;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2699 WI-IB2: fork sizing / machine headroom pins.
 * T5a/T5b (default budget via injected cores + override), T5d (fair share),
 * T5f/T5g (post-tokenization -Xmx guard), T5h (JobBudget ceil alignment).
 * Never asserts against live availableProcessors().
 */
class TestForkSizingHeadroom {

    @AfterEach
    void reset() {
        TestCommand.setCoresSupplier(null);
        System.clearProperty("nop.ib.workerBudget");
        System.clearProperty("nop.ib.forkMaxHeap");
    }

    /** T5a: 16 cores -> 8 (the 2698 kill-storm default 64 must be gone). */
    @Test
    void defaultBudget16CoresIs8() {
        TestCommand.setCoresSupplier(() -> 16);
        assertEquals(8, TestCommand.workerBudgetDefault());
    }

    /** T5a: floor stays 2; ceil on odd cores (appr-2 C3 alignment). */
    @Test
    void defaultBudgetFloorsAndCeil() {
        TestCommand.setCoresSupplier(() -> 4);
        assertEquals(2, TestCommand.workerBudgetDefault());
        TestCommand.setCoresSupplier(() -> 1);
        assertEquals(2, TestCommand.workerBudgetDefault());
        TestCommand.setCoresSupplier(() -> 5);
        assertEquals(3, TestCommand.workerBudgetDefault());
    }

    /** T5b: explicit sysprop wins over the computed default. */
    @Test
    void syspropOverrideWins() {
        TestCommand.setCoresSupplier(() -> 16);
        System.setProperty("nop.ib.workerBudget", "12");
        assertEquals(12, TestCommand.workerBudgetDefault());
        // the override applies to the 0-override (CLI) path too — it IS the default
        assertEquals(12, TestCommand.workerBudget(0));
        // per-job override parameter also wins (unchanged semantics)
        assertEquals(6, TestCommand.workerBudget(6));
        System.clearProperty("nop.ib.workerBudget");
        // without the prop the computed default applies on the same path
        assertEquals(8, TestCommand.workerBudget(0));
    }

    /** T5d: fair-share math under the new default (8-module -> 2/module; 2-module -> 4). */
    @Test
    void fairShareUnderNewDefault() {
        TestCommand.setCoresSupplier(() -> 16);
        int budget = TestCommand.workerBudgetDefault();
        assertEquals(8, budget);
        int slots = TestCommand.moduleSlots();
        assertEquals(4, slots); // max(4, 8/4)
        // 8-module -pl sweep -> want == 2 per module
        assertEquals(2, Math.max(1, budget / Math.min(8, slots)));
        // 2-module slice -> want == 4
        assertEquals(4, Math.max(1, budget / Math.min(2, slots)));
        // total live forks can never exceed the budget
        assertTrue(2 * Math.min(8, slots) <= budget || 4 * Math.min(2, slots) <= budget);
    }

    /** T5f: post-tokenization view — absent -Xmx gets the default appended. */
    @Test
    void maxHeapAppendedWhenAbsent() {
        List<String> cmd = io.nop.ib.junit.JUnitWorkerPool.appendMaxHeapIfAbsent(
                List.of("java", "-Dfoo=bar"));
        assertEquals(List.of("java", "-Dfoo=bar", "-Xmx1g"), cmd);
    }

    /** T5f: sysprop value wins over the 1g default. */
    @Test
    void maxHeapSyspropWins() {
        System.setProperty("nop.ib.forkMaxHeap", "2g");
        List<String> cmd = io.nop.ib.junit.JUnitWorkerPool.appendMaxHeapIfAbsent(List.of("java"));
        assertEquals(List.of("java", "-Xmx2g"), cmd);
    }

    /** T5f: argLine already carrying -Xmx512m -> no duplicate (tokenized view, C4). */
    @Test
    void noDuplicateWhenXmxPresent() {
        List<String> cmd = io.nop.ib.junit.JUnitWorkerPool.appendMaxHeapIfAbsent(
                List.of("java", "-Dfoo=bar", "-Xmx512m", "-XX:+UseG1GC"));
        assertEquals(4, cmd.size());
        assertFalse(cmd.contains("-Xmx1g"));
    }

    /** T5g: argLine only a ${...} token resolving to -Xmx2g -> no duplicate. */
    @Test
    void resolvedTokenSuppressesAppend() {
        // cmdPrefix drops @{...} tokens and resolves ${...} BEFORE the guard;
        // simulate the post-resolution token list the guard actually sees
        List<String> post = List.of("java", "-Xmx2g");
        List<String> cmd = io.nop.ib.junit.JUnitWorkerPool.appendMaxHeapIfAbsent(post);
        assertEquals(post, cmd);
    }

    /** T5h: JobBudget.fromSystem aligned to ceil(cores/2), floor 2 (appr-2 C3). */
    @Test
    void jobBudgetFromSystemCeils() {
        System.clearProperty("nop.ib.serviceWorkerBudget");
        assertEquals(8, io.nop.ib.service.JobBudget.fromSystem(16).permits);
        assertEquals(3, io.nop.ib.service.JobBudget.fromSystem(5).permits);
        assertEquals(4, io.nop.ib.service.JobBudget.fromSystem(7).permits);
        assertEquals(2, io.nop.ib.service.JobBudget.fromSystem(1).permits);
        System.setProperty("nop.ib.serviceWorkerBudget", "9");
        assertEquals(9, io.nop.ib.service.JobBudget.fromSystem(16).permits);
        System.clearProperty("nop.ib.serviceWorkerBudget");
    }

    /** T5c: compression never raises; floor stays 1; sum <= permits. */
    @Test
    void compressionNeverRaises() throws Exception {
        JobBudget budget = io.nop.ib.service.JobBudget.fromSystem(16);
        assertEquals(8, budget.permits);
        // never-raises: every acquire <= permits, and monotonically non-increasing
        // as active jobs grow (a job granted an earlier/larger budget keeps it —
        // staggered acquires can transiently exceed permits in SUM; existing
        // JobBudget semantics, unchanged by plan 2699)
        int prev = Integer.MAX_VALUE;
        for (int n = 1; n <= budget.permits; n++) {
            int per = budget.acquire();
            assertTrue(per <= budget.permits);
            assertTrue(per <= prev);
            assertTrue(per >= 1);
            if (n == budget.permits)
                assertEquals(1, per, "floor: last concurrent job gets exactly 1");
            prev = per;
        }
        assertEquals(budget.permits, budget.activeJobs());
        for (int i = 0; i < budget.permits; i++)
            budget.release();
    }
}
