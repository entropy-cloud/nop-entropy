package io.nop.stream.rocksdb;

import io.nop.stream.core.common.state.backend.IKeyedStateBackend;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AR-3 regression pin (2026-12-01 audit, plan 2597 Phase 2): two keyed
 * backends created from the SAME {@link RocksDBStateBackend} factory must get
 * isolated RocksDB directories. The pre-fix shared-path behavior made the
 * second open fail on the RocksDB LOCK file — i.e. any parallelism>1 job (or
 * a second keyed operator) crashed at open. Mutation note: reverting
 * {@code createKeyedStateBackend} to the raw shared {@code dbPath} turns the
 * second-open assertion red.
 */
class TestBackendDirectoryIsolation {

    @TempDir
    Path tempDir;

    @Test
    void twoBackendsFromSameFactoryGetIsolatedDirectoriesAndBothOpen() {
        RocksDBStateBackend factory = new RocksDBStateBackend(
                tempDir.resolve("db").toString(), 4, null);

        IKeyedStateBackend<String> first = factory.createKeyedStateBackend(String.class);
        IKeyedStateBackend<String> second = factory.createKeyedStateBackend(String.class);

        assertNotEquals(tempDir.resolve("db").toString(),
                tempDir.resolve("db/inst-0").toString(),
                "sanity: derived path differs");

        // Both must be open simultaneously (pre-fix: second open threw
        // ERR_STREAM_STATE_ERROR "Failed to open RocksDB ... LOCK").
        String dbPath1 = ((RocksDBKeyedStateBackend<String>) first).getDbPath();
        String dbPath2 = ((RocksDBKeyedStateBackend<String>) second).getDbPath();
        assertNotEquals(dbPath1, dbPath2,
                "AR-3: backends from one factory must not share a RocksDB directory");
        // REG-9: slot 0 also uses a derived inst-N directory, not the bare root.
        assertTrue(dbPath1.endsWith("inst-0"),
                "REG-9: slot 0 must use a derived inst-N directory, got " + dbPath1);
        assertTrue(dbPath2.endsWith("inst-1"),
                "slot 1 must use inst-1, got " + dbPath2);
        assertTrue(dbPath1.startsWith(tempDir.resolve("db").toString())
                        && dbPath2.startsWith(tempDir.resolve("db").toString()),
                "derived directories stay under the configured root");

        // REG-9: no RocksDB files leak into the bare dbPath root alongside inst-N.
        try (java.util.stream.Stream<Path> entries = java.nio.file.Files.list(tempDir.resolve("db"))) {
            java.util.List<String> names = entries.map(p -> p.getFileName().toString()).toList();
            assertTrue(names.stream().allMatch(n -> n.matches("inst-\\d+")),
                    "REG-9: dbPath root must contain only inst-N dirs, got " + names);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }

        first.close();
        second.close();

        // REG-9: on-close ownership release lets a NEW factory on the same root
        // reuse slot 0 without LOCK collision (live backend protection released).
        RocksDBStateBackend freshFactory = new RocksDBStateBackend(
                tempDir.resolve("db").toString(), 4, null);
        IKeyedStateBackend<String> reOpened = freshFactory.createKeyedStateBackend(String.class);
        reOpened.close();
    }

    @Test
    void concurrentFactoriesOnSameRootGetDistinctSlots() {
        RocksDBStateBackend factory1 = new RocksDBStateBackend(
                tempDir.resolve("shared-root").toString(), 4, null);
        RocksDBStateBackend factory2 = new RocksDBStateBackend(
                tempDir.resolve("shared-root").toString(), 4, null);

        // Pre-fix: both factories' slot 0 opened the SAME bare root — the second
        // open failed on the LOCK file.
        IKeyedStateBackend<String> first = factory1.createKeyedStateBackend(String.class);
        IKeyedStateBackend<String> second = factory2.createKeyedStateBackend(String.class);
        assertNotEquals(((RocksDBKeyedStateBackend<String>) first).getDbPath(),
                ((RocksDBKeyedStateBackend<String>) second).getDbPath(),
                "concurrent factories must claim distinct inst-N directories");
        first.close();
        second.close();
    }

    @Test
    void startupCleanupReclaimsOrphanedButNotLiveInstDirs() throws Exception {
        Path root = tempDir.resolve("cleanup-root");
        java.nio.file.Files.createDirectories(root.resolve("inst-7"));
        java.nio.file.Files.createDirectories(root.resolve("not-an-inst-dir"));
        java.nio.file.Files.writeString(root.resolve("inst-7/MANIFEST-000001"), "x");
        java.nio.file.Files.writeString(root.resolve("not-an-inst-dir/user-file.txt"), "keep");

        // Simulate a PRE-RESTART orphan: canSafelyReclaim's claim-vs-reclaim race
        // guard skips any inst-N dir whose mtime is >= the reclaiming JVM's start
        // (it may belong to a concurrent claimer that has not created its LOCK
        // file yet). Backdate the orphan past any plausible process start so the
        // fixture matches the "leftover from an older run" scenario the guard
        // is designed to reclaim.
        java.nio.file.Files.getFileAttributeView(root.resolve("inst-7"),
                java.nio.file.attribute.BasicFileAttributeView.class).setTimes(
                java.nio.file.attribute.FileTime.fromMillis(
                        System.currentTimeMillis() - java.time.Duration.ofDays(365).toMillis()),
                null, null);

        // Live backend (in-JVM) under the SAME root: its inst dir must survive cleanup.
        RocksDBStateBackend liveFactory = new RocksDBStateBackend(root.toString(), 4, null);
        RocksDBKeyedStateBackend<String> live = (RocksDBKeyedStateBackend<String>)
                liveFactory.createKeyedStateBackend(String.class);
        Path liveDir = java.nio.file.Path.of(live.getDbPath());
        java.nio.file.Files.writeString(liveDir.resolve("LOCK"), "");

        // Second factory instance triggers startup cleanup.
        RocksDBStateBackend cleaner = new RocksDBStateBackend(root.toString(), 4, null);
        IKeyedStateBackend<String> ignored = cleaner.createKeyedStateBackend(String.class);

        assertFalse(java.nio.file.Files.exists(root.resolve("inst-7")),
                "REG-9: orphaned inst-N dir without active ownership must be reclaimed at startup");
        assertTrue(java.nio.file.Files.isDirectory(root.resolve("not-an-inst-dir")),
                "non-inst-N directories must never be touched");
        assertTrue(java.nio.file.Files.isDirectory(liveDir),
                "live in-JVM backend's directory must survive startup cleanup");
        assertTrue(java.nio.file.Files.exists(liveDir.resolve("LOCK")),
                "live backend's LOCK file must survive startup cleanup");

        ignored.close();
        live.close();
    }

    @Test
    void incrementalCheckpointDefaultsOffUntilSegmentStoreWiringExists() {
        RocksDBStateBackend factory = new RocksDBStateBackend(
                tempDir.resolve("db2").toString(), 4, null);
        RocksDBKeyedStateBackend<String> backend =
                (RocksDBKeyedStateBackend<String>) factory.createKeyedStateBackend(String.class);
        // AR-3(c): default-off until an ISegmentStore has task-side production
        // wiring — the previous default-true produced typed restore failures
        // for every job that took the default.
        assertTrue(!backend.isIncrementalCheckpointEnabled(),
                "incremental checkpoint must default OFF (opt-in) until segment store wiring exists");
        backend.close();
    }
}
