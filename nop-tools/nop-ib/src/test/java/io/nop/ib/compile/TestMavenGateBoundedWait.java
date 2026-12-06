package io.nop.ib.compile;

import io.nop.ib.NopIbException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * IB-FIX-8 (2026-12-06) pins: the in-process Maven gate used to be acquired
 * with an UNBOUNDED {@code Semaphore.acquire()} on the service lane thread. A
 * leaked or wedged permit made the job sit silent forever with zero child
 * processes and no log writes — the 1,398-second zombie of 2026-12-06
 * (stage=compile, nothing thrown, nothing written). The wait must be BOUNDED
 * and fail LOUDLY: starvation raises {@link NopIbException} within the
 * configured gate timeout, freeing the lane, instead of blocking forever.
 */
class TestMavenGateBoundedWait {

    @Test
    void gateStarvationFailsLoudlyWithinBound(@TempDir Path repo) throws Exception {
        int drained = MavenFallback.gateDrainForTest();
        assertTrue(drained > 0, "test must have drained at least one gate permit");
        String prev = System.getProperty("nop.ib.mavenGateTimeoutMillis");
        System.setProperty("nop.ib.mavenGateTimeoutMillis", "1000");
        try {
            MavenFallback fb = new MavenFallback(repo, Duration.ofMinutes(30));
            StringBuilder out = new StringBuilder();
            StringBuilder err = new StringBuilder();
            long t0 = System.nanoTime();
            // All permits are held by this test thread — the old code would hang
            // here forever (pin: this call must THROW, not block).
            NopIbException e = assertThrows(NopIbException.class,
                    () -> fb.delegate("compile -q", out, err));
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            assertTrue(e.getMessage().contains("gate starved"),
                    "starvation must be named: " + e.getMessage());
            assertTrue(elapsedMs < 15_000,
                    "gate wait must be bounded, took " + elapsedMs + "ms");
            assertTrue(out.toString().isEmpty(),
                    "no mvn process may be launched without a permit");
        } finally {
            if (prev == null)
                System.clearProperty("nop.ib.mavenGateTimeoutMillis");
            else
                System.setProperty("nop.ib.mavenGateTimeoutMillis", prev);
            MavenFallback.gateReleaseForTest(drained);
        }
    }
}
