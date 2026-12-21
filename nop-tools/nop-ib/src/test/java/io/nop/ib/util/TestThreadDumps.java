package io.nop.ib.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Watchdog thread-dump capture: a hung child JVM's stack must be reachable
 * via jcmd before the kill, and the helper must stay null-safe (no jcmd,
 * dead pid) — diagnostics must never worsen the teardown.
 */
class TestThreadDumps {

    @Test
    void captureReturnsThreadStatesOfALiveJvm() {
        // jcmd only attaches to JVMs: probe the current test JVM itself
        long pid = ProcessHandle.current().pid();
        String dump = ThreadDumps.capture(pid, 20_000L);
        assertNotNull(dump, "jcmd should capture a live same-user JVM");
        assertTrue(dump.contains("java.lang.Thread.State"),
                "dump must contain thread states");
        assertTrue(dump.contains("\"main\""), "dump must contain the main thread");
    }

    @Test
    void captureReturnsNullForDeadOrUnknownPid() {
        assertNull(ThreadDumps.capture(999_999_999L, 5_000L),
                "unknown pid must degrade to null, not throw");
    }

    @Test
    void locateJcmdFindsTheTestJvmTool() {
        Path jcmd = ThreadDumps.locateJcmd();
        assertNotNull(jcmd, "test JVM must ship jcmd");
        assertTrue(Files.isRegularFile(jcmd));
    }
}
