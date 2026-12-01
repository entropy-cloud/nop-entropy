package io.nop.stream.rocksdb;

import io.nop.stream.core.common.state.backend.IKeyedStateBackend;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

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
                tempDir.resolve("db/inst-1").toString(),
                "sanity: derived path differs");

        // Both must be open simultaneously (pre-fix: second open threw
        // ERR_STREAM_STATE_ERROR "Failed to open RocksDB ... LOCK").
        String dbPath1 = ((RocksDBKeyedStateBackend<String>) first).getDbPath();
        String dbPath2 = ((RocksDBKeyedStateBackend<String>) second).getDbPath();
        assertNotEquals(dbPath1, dbPath2,
                "AR-3: backends from one factory must not share a RocksDB directory");
        assertTrue(dbPath1.startsWith(tempDir.resolve("db").toString())
                        && dbPath2.startsWith(tempDir.resolve("db").toString()),
                "derived directories stay under the configured root");

        first.close();
        second.close();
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
