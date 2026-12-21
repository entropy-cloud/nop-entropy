package io.nop.ib.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Fork ledger persistence (`.nop-ib/forks.pids`): children of a dead service
 * process are invisible to the in-memory registry, so the ledger must make
 * them reapable across restarts — while never killing an OS-recycled PID
 * (start-instant guard).
 */
class TestProcessTrackerLedger {

    @TempDir
    Path root;

    private static Process spawn() throws Exception {
        return new ProcessBuilder("sleep", "30").start();
    }

    private List<String> ledgerLines() throws Exception {
        Path file = root.toRealPath().resolve(".nop-ib").resolve("forks.pids");
        if (!Files.isRegularFile(file))
            return List.of();
        return Files.readAllLines(file);
    }

    /** destroyForcibly is asynchronous: wait boundedly for the pid to die. */
    private static void assertDies(long pid, String message) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (ProcessHandle.of(pid).map(h -> !h.isAlive()).orElse(true))
                return;
            Thread.sleep(50);
        }
        assertTrue(ProcessHandle.of(pid).map(h -> !h.isAlive()).orElse(true), message);
    }

    @Test
    void registerAppendsLedgerEntryWithStartInstantAndUnregisterRemovesIt() throws Exception {
        Process p = spawn();
        try {
            ProcessTracker.register(root, p);
            List<String> lines = ledgerLines();
            assertEquals(1, lines.size(), "register must persist exactly one ledger line");
            String[] parts = lines.get(0).trim().split("\\s+");
            assertEquals(String.valueOf(p.pid()), parts[0], "ledger must record the child pid");
            long expectedStart = ProcessHandle.of(p.pid()).orElseThrow()
                    .info().startInstant().orElseThrow().getEpochSecond();
            assertEquals(String.valueOf(expectedStart), parts[1],
                    "ledger must record the child start instant");
            ProcessTracker.unregister(root, p);
            assertTrue(ledgerLines().isEmpty() || ledgerLines().get(0).isBlank(),
                    "unregister must drop the ledger line");
        } finally {
            ProcessTracker.killProcessTree(p);
        }
    }

    @Test
    void reapOrphansKillsRecordedUntrackedProcess() throws Exception {
        Process orphan = spawn();
        try {
            long startSec = ProcessHandle.of(orphan.pid()).orElseThrow()
                    .info().startInstant().orElseThrow().getEpochSecond();
            // simulate a dead service's ledger: recorded, but not in the LIVE map
            Files.createDirectories(root.toRealPath().resolve(".nop-ib"));
            Files.writeString(
                    root.toRealPath().resolve(".nop-ib/forks.pids").toAbsolutePath(),
                    orphan.pid() + " " + startSec + "\n");
            assertEquals(1, ProcessTracker.reapOrphans(root),
                    "recorded untracked child must be reaped");
            assertDies(orphan.pid(), "the orphan must be dead after reapOrphans");
            assertTrue(ledgerLines().isEmpty() || ledgerLines().get(0).isBlank(),
                    "reaped entry must be dropped from the ledger");
        } finally {
            ProcessTracker.killProcessTree(orphan);
        }
    }

    @Test
    void reapOrphansSparesRecycledPidWithMismatchedStartInstant() throws Exception {
        Process p = spawn();
        try {
            // recorded start instant deliberately wrong: a recycled PID must never match
            Files.createDirectories(root.toRealPath().resolve(".nop-ib"));
            Files.writeString(
                    root.toRealPath().resolve(".nop-ib/forks.pids").toAbsolutePath(),
                    p.pid() + " 1\n");
            assertEquals(0, ProcessTracker.reapOrphans(root),
                    "start-instant mismatch must suppress the kill");
            assertTrue(ProcessHandle.of(p.pid()).orElseThrow().isAlive(),
                    "the live process must not be killed on a mismatched record");
        } finally {
            ProcessTracker.killProcessTree(p);
        }
    }

    @Test
    void killAllReapsLedgerOrphansTogetherWithTrackedProcesses() throws Exception {
        Process tracked = spawn();
        Process orphan = spawn();
        try {
            ProcessTracker.register(root, tracked);
            long startSec = ProcessHandle.of(orphan.pid()).orElseThrow()
                    .info().startInstant().orElseThrow().getEpochSecond();
            // register() rewrote the ledger with only `tracked`; re-append the orphan
            Path file = root.toRealPath().resolve(".nop-ib/forks.pids");
            Files.writeString(file, Files.readString(file) + orphan.pid() + " " + startSec + "\n");
            assertEquals(2, ProcessTracker.killAll(root),
                    "killAll must kill the tracked child and the ledger orphan");
            assertDies(tracked.pid(), "tracked child must be dead");
            assertDies(orphan.pid(), "ledger orphan must be dead");
        } finally {
            ProcessTracker.killProcessTree(tracked);
            ProcessTracker.killProcessTree(orphan);
        }
    }
}
