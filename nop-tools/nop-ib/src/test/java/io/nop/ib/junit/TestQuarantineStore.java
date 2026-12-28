package io.nop.ib.junit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2698 (WI-IB1) pins for {@link QuarantineStore}: trip at N hard kills,
 * window expiry, persistence across restart, concurrent-save integrity,
 * NOP_IB_QUARANTINE=off bypass, and green-reset semantics.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class TestQuarantineStore {

    private static final String CLS = "com.example.HungTest";

    @Test
    void tripsAtThirdHardKillAndStaysQuarantined(@TempDir Path repo) {
        QuarantineStore s = QuarantineStore.load(repo);
        assertFalse(s.shouldSkip(CLS));
        assertFalse(s.recordKill(CLS, 300_000L, "dump-1"), "kill #1 must not trip");
        assertFalse(s.shouldSkip(CLS));
        assertFalse(s.recordKill(CLS, 300_000L, "dump-2"), "kill #2 must not trip");
        assertFalse(s.shouldSkip(CLS));
        assertTrue(s.recordKill(CLS, 300_000L, "dump-3"), "kill #3 must trip");
        assertTrue(s.shouldSkip(CLS), "quarantined class must be skipped");
        // a green run does NOT lift an active quarantine (explicit reset required)
        s.recordSuccess(CLS);
        assertTrue(s.shouldSkip(CLS),
                "a single green success must not lift an active quarantine");
    }

    @Test
    void killOutsideWindowExpiresAndCounterRestarts(@TempDir Path repo) throws Exception {
        System.setProperty("nop.ib.quarantine.windowDays", "0");
        try {
            QuarantineStore s = QuarantineStore.load(repo);
            s.recordKill(CLS, 300_000L, "dump-1");
            s.recordKill(CLS, 300_000L, "dump-2");
            // windowDays=0 => any positive age is out of window; expiry is
            // age > windowMs, so a strictly positive age must elapse first
            // (same-millisecond accesses are still "in window" and must not
            // make this pin timing-dependent)
            Thread.sleep(20);
            assertEquals(1, s.killNumberIfKilled(CLS),
                    "stale kills must not count into a new window");
            assertFalse(s.shouldSkip(CLS));
        } finally {
            System.clearProperty("nop.ib.quarantine.windowDays");
        }
    }

    @Test
    void quarantinePersistsAcrossRestart(@TempDir Path repo) {
        QuarantineStore s = QuarantineStore.load(repo);
        s.recordKill(CLS, 300_000L, "dump-1");
        s.recordKill(CLS, 300_000L, "dump-2");
        s.recordKill(CLS, 300_000L, "dump-3");
        // simulate a service restart: fresh load from the same .nop-ib state file
        QuarantineStore reloaded = QuarantineStore.load(repo);
        assertTrue(reloaded.shouldSkip(CLS),
                "quarantine must survive a restart via .nop-ib/test-quarantine.json");
        assertEquals(4, reloaded.killNumberIfKilled(CLS), "kill count must persist");
    }

    @Test
    void greenSuccessResetsCounterBeforeQuarantine(@TempDir Path repo) {
        QuarantineStore s = QuarantineStore.load(repo);
        s.recordKill(CLS, 300_000L, "dump-1");
        s.recordKill(CLS, 300_000L, "dump-2");
        s.recordSuccess(CLS);
        assertEquals(1, s.killNumberIfKilled(CLS),
                "a completed green run resets the kill counter");
        assertFalse(s.shouldSkip(CLS));
    }

    @Test
    void concurrentSavesNeverCorruptStateFile(@TempDir Path repo) throws Exception {
        QuarantineStore s = QuarantineStore.load(repo);
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        for (int i = 0; i < threads; i++) {
            final String cls = "com.example.Hung" + i;
            pool.submit(() -> {
                ready.countDown();
                go.await();
                for (int k = 0; k < 5; k++)
                    s.recordKill(cls, 300_000L, "dump-" + k);
                return null;
            });
        }
        ready.await();
        go.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        // the file must still be parseable and every entry's count readable
        QuarantineStore reloaded = QuarantineStore.load(repo);
        for (int i = 0; i < threads; i++)
            assertTrue(reloaded.shouldSkip("com.example.Hung" + i),
                    "each class hit the threshold via concurrent saves");
    }

    @Test
    void offFlagBypassesTripAndSkip(@TempDir Path repo) {
        QuarantineStore s = QuarantineStore.load(repo);
        s.recordKill(CLS, 300_000L, "dump-1");
        s.recordKill(CLS, 300_000L, "dump-2");
        s.recordKill(CLS, 300_000L, "dump-3");
        System.setProperty("nop.ib.quarantine", "off");
        try {
            assertTrue(QuarantineStore.disabled(), "off sysprop must be visible");
            assertFalse(s.shouldSkip(CLS),
                    "NOP_IB_QUARANTINE=off must bypass an active quarantine");
        } finally {
            System.clearProperty("nop.ib.quarantine");
        }
        assertTrue(s.shouldSkip(CLS), "clearing the flag restores the quarantine");
    }

    @Test
    void resetPatternClearsMatchingEntries(@TempDir Path repo) {
        QuarantineStore s = QuarantineStore.load(repo);
        s.recordKill(CLS, 300_000L, "dump-1");
        s.recordKill(CLS, 300_000L, "dump-2");
        s.recordKill(CLS, 300_000L, "dump-3");
        s.recordKill("com.example.Other", 300_000L, null);
        s.recordKill("com.example.Other", 300_000L, null);
        s.recordKill("com.example.Other", 300_000L, null);
        s.reset("com\\.example\\.Hung.*");
        assertFalse(s.shouldSkip(CLS), "matching entries must be cleared");
        assertTrue(s.shouldSkip("com.example.Other"), "non-matching entries stay");
    }

    @Test
    void snapshotCarriesKillEvidenceForJsonPayload(@TempDir Path repo) {
        QuarantineStore s = QuarantineStore.load(repo);
        s.recordKill(CLS, 310_000L, "thread dump body");
        Map<String, Object> snap = s.snapshot(List.of(CLS));
        assertTrue(snap.containsKey(CLS));
        @SuppressWarnings("unchecked")
        Map<String, Object> entry = (Map<String, Object>) snap.get(CLS);
        assertNotEquals(null, entry.get("kills"));
        assertEquals(1, ((Number) entry.get("kills")).intValue());
        assertTrue(((Number) entry.get("lastKillMs")).longValue() > 0);
        assertTrue(String.valueOf(entry).contains("310000"),
                "elapsed evidence must be in the record: " + entry);
    }

    @Test
    void stateFileLivesUnderNopIbStateDir(@TempDir Path repo) {
        QuarantineStore.load(repo).recordKill(CLS, 300_000L, null);
        assertTrue(Files.isRegularFile(repo.resolve(".nop-ib").resolve("test-quarantine.json")),
                "state file convention: <repoRoot>/.nop-ib/test-quarantine.json");
    }
}
