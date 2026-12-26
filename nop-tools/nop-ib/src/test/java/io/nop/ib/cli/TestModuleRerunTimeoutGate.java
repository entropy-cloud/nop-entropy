package io.nop.ib.cli;

import io.nop.ib.junit.JUnitForkExecutor;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2619 Phase 2: a watchdog timeout is deterministic, so the module-level
 * differential rerun must not execute the timed-out class again for up to the
 * full rerun cap. The decision helper is the production gate.
 */
class TestModuleRerunTimeoutGate {

    private static JUnitForkExecutor.ForkResult fork(int exit, Map<String, Object> summary) {
        return new JUnitForkExecutor.ForkResult(exit, summary, List.of());
    }

    @Test
    void timedOutSummarySkipsRerun() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("failures", 1);
        s.put("timedOut", true);
        assertFalse(TestCommand.shouldAttemptModuleRerun(fork(1, s), List.of("A"), false, false));
    }

    @Test
    void failedDetailTimeoutIsDetectedToo() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("failures", 1);
        s.put("failed", List.of(Map.of("class", "A", "timedOut", "true")));
        assertTrue(TestCommand.hasTimedOut(s));
        assertFalse(TestCommand.shouldAttemptModuleRerun(fork(1, s), List.of("A"), false, false));
    }

    @Test
    void plainFailureStillReruns() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("failures", 1);
        assertTrue(TestCommand.shouldAttemptModuleRerun(fork(1, s), List.of("A"), false, false));
    }

    @Test
    void perClassIsolationOrPartialStillSkips() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("failures", 1);
        assertFalse(TestCommand.shouldAttemptModuleRerun(fork(1, s), List.of("A"), true, false));
        assertFalse(TestCommand.shouldAttemptModuleRerun(fork(1, s), List.of("A"), false, true));
    }
}
