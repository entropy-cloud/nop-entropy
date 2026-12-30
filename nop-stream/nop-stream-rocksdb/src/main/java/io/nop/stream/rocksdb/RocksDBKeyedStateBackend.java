/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://github.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.rocksdb;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import io.nop.stream.core.checkpoint.incremental.IncrementalSnapshotResult;
import io.nop.stream.core.checkpoint.incremental.SharedStateHandle;
import io.nop.stream.core.checkpoint.storage.ISegmentStore;
import io.nop.stream.rocksdb.incremental.RocksDBIncrementalRestore;
import io.nop.stream.rocksdb.incremental.RocksDBIncrementalSnapshotStrategy;
import io.nop.stream.core.common.state.AggregatingState;
import io.nop.stream.core.common.state.AggregatingStateDescriptor;
import io.nop.stream.core.common.functions.AggregateFunction;
import io.nop.stream.core.common.state.InternalAppendingState;
import io.nop.stream.core.common.state.InternalListState;
import io.nop.stream.core.common.state.ListState;
import io.nop.stream.core.common.state.ListStateDescriptor;
import io.nop.stream.core.common.state.MapState;
import io.nop.stream.core.common.state.MapStateDescriptor;
import io.nop.stream.core.common.state.ReducingState;
import io.nop.stream.core.common.state.ReducingStateDescriptor;
import io.nop.stream.core.common.state.StateDescriptor;
import io.nop.stream.core.common.state.StateMigrationFunction;
import io.nop.stream.core.common.state.StateMigrationRegistry;
import io.nop.stream.core.common.state.StateSchemaResolver;
import io.nop.stream.core.common.state.StateTtlConfig;
import io.nop.stream.core.common.state.SystemTtlTimeProvider;
import io.nop.stream.core.common.state.TtlContext;
import io.nop.stream.core.common.state.TtlTimeProvider;
import io.nop.stream.core.common.state.ValueState;
import io.nop.stream.core.common.state.ValueStateDescriptor;
import io.nop.stream.core.checkpoint.SerializerFingerprint;
import io.nop.stream.core.common.state.backend.IInternalStateBackend;
import io.nop.stream.core.common.state.backend.MigratableKeyedState;
import io.nop.stream.core.common.state.backend.StateSnapshot;
import io.nop.stream.core.common.state.shard.KeyGroup;
import io.nop.stream.core.common.state.shard.KeyGroupAssignment;
import io.nop.stream.core.common.state.shard.KeyGroupRange;
import io.nop.stream.core.exceptions.StreamException;

import org.rocksdb.ColumnFamilyDescriptor;
import org.rocksdb.ColumnFamilyHandle;
import org.rocksdb.ColumnFamilyOptions;
import org.rocksdb.DBOptions;
import org.rocksdb.Options;
import org.rocksdb.RocksDB;
import org.rocksdb.RocksDBException;
import org.rocksdb.RocksIterator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ACTUAL_TYPE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_EXPECTED_TYPE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_EXPECTED_CHECKSUM;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ACTUAL_CHECKSUM;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_STATE_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_STATE_ERROR;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_STATE_SCHEMA_MISMATCH;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_TYPE_MISMATCH;

/**
 * RocksDB-backed implementation of {@link IInternalStateBackend}.
 *
 * <p>Each registered state maps to one RocksDB column family. The composite
 * storage key encodes (namespace, shard-id, raw-key) as length-prefixed bytes.
 * Values are JSON-serialized via {@code JsonTool}.
 *
 * <p>The backend assumes single-threaded access (mailbox model), matching the
 * memory backend. RocksDB native handles are not thread-safe and do not need
 * synchronization under this assumption.
 */
public class RocksDBKeyedStateBackend<K> implements IInternalStateBackend<K> {

    private static final long serialVersionUID = 1L;

    private static final Logger LOG = LoggerFactory.getLogger(RocksDBKeyedStateBackend.class);

    static {
        RocksDB.loadLibrary();
    }

    private final Class<K> keyType;
    /**
     * Job-global key-group upper bound. Replaces the legacy
     * {@code shardCount} field; semantics are identical (key&#8594;group modulus).
     */
    private final int maxParallelism;
    private final String dbPath;
    private final RocksDBOptionConfig optionConfig;

    /**
     * When {@code true}, {@link #snapshotState()} takes the incremental
     * path — a native RocksDB checkpoint is created and SST files are content-addressed
     * (see {@link RocksDBIncrementalSnapshotStrategy}). Defaults to {@code true}
     * (plan 2511 C5-002, adjudication ⑤): within the "state beyond heap" envelope
     * the DEFAULT checkpoint path must not deserialize and materialize the whole
     * state library into an on-heap object graph (2-5x amplification, periodic
     * OOM face). The full-scan JSON path remains available as an explicit opt-out
     * ({@link #setIncrementalCheckpointEnabled(boolean) setIncrementalCheckpointEnabled(false)}),
     * guarded by the materialize-entry threshold
     * ({@link NopStreamRocksdbConfigs#SNAPSHOT_MATERIALIZE_MAX_ENTRIES}).
     */
    // AR-3(c) fix (2026-12-01 audit): default OFF. The previous default-true
    // was incoherent: no production path wires an ISegmentStore into the
    // task-side backend, so restoreIncremental failed typed for every job that
    // took the default. Incremental is now an explicit opt-in — a job enables
    // it on the coordinator AND supplies a segment store (coordinator-side
    // validateIncrementalConfig fail-fasts); the wiring pins the task-side
    // form from the coordinator mode (TaskCheckpointWiring).
    private boolean incrementalCheckpointEnabled = false;

    /**
     * Full-scan opt-out guard (plan 2511 C5-002): maximum number of entries the
     * full JSON snapshot path may materialize into the heap. {@code <= 0}
     * disables the guard (explicit self-assumed risk). Default from
     * {@link NopStreamRocksdbConfigs#SNAPSHOT_MATERIALIZE_MAX_ENTRIES}.
     */
    private long snapshotMaterializeMaxEntries =
            NopStreamRocksdbConfigs.SNAPSHOT_MATERIALIZE_MAX_ENTRIES.get();

    /**
     * Base directory under which per-checkpoint directories ({@code cp-{id}}) are
     * created by the incremental strategy. Defaults to {@code dbPath + "-checkpoints"}.
     */
    private String checkpointBaseDir;

    private final transient AtomicLong incrementalSnapshotIdCounter = new AtomicLong(0);

    private transient RocksDB db;
    private transient ColumnFamilyHandle defaultCF;
    private transient Map<String, ColumnFamilyHandle> cfHandles;
    private transient DBOptions dbOptions;
    private transient ColumnFamilyOptions cfOptions;

    // Plan 369 Phase 3 memory-control preset (all null when the option config
    // leaves the knobs at 0 — the pre-preset native option set is unchanged).
    // Native handles held for close(); closed AFTER the db that references them.
    private transient org.rocksdb.Cache blockCache;
    private transient org.rocksdb.WriteBufferManager writeBufferManager;
    private transient org.rocksdb.Filter bloomFilter;

    private transient K currentKey;
    private transient Object currentNamespace = DEFAULT_NAMESPACE;

    @SuppressWarnings("unchecked")
    private final Map<String, Object> states = new LinkedHashMap<>();

    /**
     * Live {@code AggregateFunction} providers keyed by state name,
     * consulted by {@code RocksDBSnapshotSerDe} restore (preferred over
     * class-name reflection, which fails for capturing anonymous classes /
     * lambdas). Operators register their descriptor's function before restore
     * runs (e.g. {@code WindowOperator}).
     */
    private final Map<String, AggregateFunction<?, ?, ?>> restoreAggregateFunctions = new java.util.HashMap<>();

    private final Map<String, Class<?>> stateTypes = new LinkedHashMap<>();

    @SuppressWarnings("unchecked")
    private final Map<String, StateDescriptor<?>> restoredDescriptors = new LinkedHashMap<>();

    /**
     * plan 2511 C5-002 (dual-path migration invariant): schema headers carried by
     * an INCREMENTAL checkpoint restore ({@code restoredSchemas} entry =
     * {@code [stateType, restored descriptor]} reconstructed by
     * {@link RocksDBSnapshotSerDe#registerRestoredSchemas}). Unlike the full-JSON
     * path — which materializes a state object per restored state — the
     * incremental path copies raw SST bytes and creates no state objects, so the
     * first live {@code getXxxState(...)} after an incremental restore must run
     * the same schema-compatibility verification (migration-or-fail-fast) the
     * full path performs; otherwise a restored checkpoint written with an older
     * schema would be silently read with the new serializer (silent corruption).
     */
    private final Map<String, RestoredSchema> restoredSchemas = new LinkedHashMap<>();

    /** One incremental-restore schema header: state type + reconstructed descriptor. */
    record RestoredSchema(String stateType, StateDescriptor<?> descriptor) {
    }

    void putRestoredSchema(String name, String stateType, StateDescriptor<?> descriptor) {
        restoredSchemas.put(name, new RestoredSchema(stateType, descriptor));
    }

    Map<String, RestoredSchema> getRestoredSchemas() {
        return restoredSchemas;
    }

    /**
     * Processing-time source used by all {@link TtlContext}s created in {@link #applyTtl}.
     * Tests inject a controllable clock here before calling {@code getState(...)} so TTL
     * expiry can be exercised deterministically without sleeping.
     */
    private TtlTimeProvider ttlClock = SystemTtlTimeProvider.INSTANCE;

    /**
     * CRA 8.44 R4-04 W-11 (C7-010; adjudication D.4): default nanotime distance between
     * two automatic sweeps — the Memory backend's default (60s), transplanted verbatim.
     * {@code <= 0} disables the automatic sweep; the explicit
     * {@link #cleanupExpiredEntries()} entry point is unaffected.
     */
    public static final long DEFAULT_TTL_SWEEP_INTERVAL_MILLIS = 60_000L;

    /** Minimum distance (nanotime) between two automatic sweeps; ≤0 disables them. */
    private long ttlSweepIntervalMillis = DEFAULT_TTL_SWEEP_INTERVAL_MILLIS;

    /** Last automatic-sweep nanotime (0 = never swept). Single-threaded mailbox model. */
    private transient long lastTtlSweepNanos;

    /** Set once any TTL config binds successfully — the gate's cheap first check. */
    private transient boolean anyTtlBound;

    /**
     * Target key-group range for partial (per-subtask) restore on the
     * full-JSON snapshot path. When non-null, {@link RocksDBSnapshotSerDe#restoreState}
     * only writes entries whose key-group id falls inside this range — the
     * in-memory entry-filter counterpart of the incremental SST range scan.
     * {@code null} restores the whole snapshot (backward compatible).
     */
    private KeyGroupRange targetKeyGroupRange;

    /**
     * Migration registry (typically {@code StreamComponents}) consulted
     * by {@link #verifySchemaCompatibility} when a restored state's checksum differs
     * from the current descriptor's checksum. When {@code null}, checksum mismatch
     * always fails fast.
     */
    private transient StateMigrationRegistry migrationRegistry;

    /** REG-9: factory-registered hook fired after native DB close releases the slot directory. */
    private transient Runnable onCloseCallback;

    void setOnCloseCallback(Runnable onCloseCallback) {
        this.onCloseCallback = onCloseCallback;
    }

    /** AR-3 test/ops seam: the effective (possibly instance-derived) DB directory. */
    public String getDbPath() {
        return dbPath;
    }

    public RocksDBKeyedStateBackend(String dbPath, Class<K> keyType, int maxParallelism,
                                    RocksDBOptionConfig optionConfig) {
        this.dbPath = dbPath;
        this.keyType = keyType;
        this.maxParallelism = maxParallelism;
        this.optionConfig = optionConfig != null ? optionConfig : new RocksDBOptionConfig();
        // Plan 369 memory-control validation BEFORE any native handle is
        // allocated: a WriteBufferManager cap without a block cache has nothing
        // to charge (the rocksdbjni binding constructs a WriteBufferManager
        // only over a Cache) — typed fail-fast, no leaked options.
        if (this.optionConfig.getWriteBufferManagerCapacity() > 0 && this.optionConfig.getBlockCacheSize() <= 0) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "writeBufferManagerCapacity")
                    .param(ARG_DETAIL, "RocksDB memory control requires blockCacheSize > 0 when "
                            + "writeBufferManagerCapacity (" + this.optionConfig.getWriteBufferManagerCapacity()
                            + ") is set: the WriteBufferManager is charged to the shared block cache "
                            + "(RocksDBOptionConfig)");
        }
        openDB();
    }

    // ------------------------------------------------------------------------
    //  RocksDB lifecycle
    // ------------------------------------------------------------------------

    private void openDB() {
        File dbDir = new File(dbPath);
        dbDir.mkdirs();

        dbOptions = new DBOptions()
                .setCreateIfMissing(true)
                .setCreateMissingColumnFamilies(true)
                .setMaxBackgroundJobs(optionConfig.getMaxBackgroundThreads());

        cfOptions = new ColumnFamilyOptions()
                .setWriteBufferSize(optionConfig.getWriteBufferSize());

        // Plan 369 Phase 3 memory-control preset: only when a knob is set does
        // this build the shared cache / write-buffer manager / bloom filter and
        // attach a custom table format. Every column family (default, existing,
        // and later-created via getOrCreateColumnFamily) shares cfOptions, so
        // one table-format wiring covers the whole DB. Conservative defaults:
        // all knobs at 0 keep the exact pre-preset option set.
        if (optionConfig.isMemoryControlEnabled()) {
            applyMemoryControlPreset();
        }

        List<ColumnFamilyDescriptor> cfDescriptors = new ArrayList<>();
        cfDescriptors.add(new ColumnFamilyDescriptor(RocksDB.DEFAULT_COLUMN_FAMILY, cfOptions));

        List<byte[]> existingCFs;
        // The Options JNI object owns native memory and must be closed on every path
        // (mirrors the try-with-resources discipline of RocksDBIncrementalRestore).
        try (Options options = new Options(dbOptions, cfOptions)) {
            existingCFs = RocksDB.listColumnFamilies(options, dbPath);
        } catch (RocksDBException e) {
            // A listing failure must never be swallowed in silence: every
            // non-default column family would then be recreated EMPTY, making
            // prior state invisibly unreachable. Keep the recovery behavior
            // (treat as a fresh DB) but surface it loudly.
            LOG.warn("RocksDB.listColumnFamilies failed for path {}; treating the database "
                    + "as empty (existing column families will be recreated and prior state "
                    + "will be invisible)", dbPath, e);
            existingCFs = Collections.emptyList();
        }
        for (byte[] cfName : existingCFs) {
            if (!Arrays.equals(cfName, RocksDB.DEFAULT_COLUMN_FAMILY)) {
                cfDescriptors.add(new ColumnFamilyDescriptor(cfName, cfOptions));
            }
        }

        List<ColumnFamilyHandle> handles = new ArrayList<>();
        try {
            db = RocksDB.open(dbOptions, dbPath, cfDescriptors, handles);
        } catch (RocksDBException e) {
            // CRA 8.44 R4-04 W-06 (C6-005; adjudication C.3): the failed open leaves
            // EVERY allocated native handle orphaned (options, the memory-control preset
            // trio, the half-filled handles list). Close them in the close() order
            // (handles → WBM → cache → bloom → cfOptions → dbOptions) before rethrowing;
            // cleanup failures ride the typed exception as suppressed —附加不替换, the
            // primary failure keeps the exact same code/message/param as before.
            List<RuntimeException> cleanupErrors = closeResourcesAfterFailedOpen(handles);
            StreamException typed = (StreamException) new StreamException(ERR_STREAM_STATE_ERROR, e)
                    .param(ARG_DETAIL, "Failed to open RocksDB at " + dbPath);
            for (RuntimeException cleanupError : cleanupErrors) {
                typed.addSuppressed(cleanupError);
            }
            throw typed;
        }

        defaultCF = handles.get(0);
        cfHandles = new HashMap<>();
        for (int i = 1; i < handles.size(); i++) {
            String name = new String(cfDescriptors.get(i).getName(), StandardCharsets.UTF_8);
            cfHandles.put(name, handles.get(i));
        }

        // Register RocksDB internal-statistics gauges at the
        // real state-backend open path. Registration into the process composite
        // registry is side-effect-free; exposure is governed by the ops server
        // (same contract as all nop.stream.* meters). The recorder is held as a
        // field: micrometer gauges keep their state object only weakly, so the
        // backend must retain the recorder for the gauges to stay alive.
        metricsRecorder = new io.nop.stream.rocksdb.metrics.RocksDBMetricsRecorder(db);
        metricsRecorder.register(io.nop.stream.core.metrics.StreamMetricsRegistries.registry());
    }

    /** Retained strongly for gauge lifetime (weak-gauge semantics). */
    private io.nop.stream.rocksdb.metrics.RocksDBMetricsRecorder metricsRecorder;

    /**
     * CRA 8.44 R4-04 W-06 (C6-005; adjudication C.3): release every native handle the
     * failed open already allocated — the half-filled handles list first (they hang off
     * nothing yet), then the memory-control preset trio in the close() order
     * (WBM → cache it charges → bloom), then the option objects. Each close's
     * RuntimeException is collected so one failure never breaks the sequence; every
     * closed field is nulled with the close() idempotence discipline. Package-private
     * on purpose: the red⑥ white-box pin calls it directly (2510-⑪ in-package seam
     * convention, no {@code *ForTest} double-hop).
     *
     * @return the collected cleanup failures (empty on a clean run) — the caller
     *         attaches them as suppressed to the typed open failure (attach, never
     *         replace)
     */
    List<RuntimeException> closeResourcesAfterFailedOpen(List<ColumnFamilyHandle> handles) {
        List<RuntimeException> errors = new ArrayList<>();
        if (handles != null) {
            for (ColumnFamilyHandle handle : handles) {
                if (handle != null) {
                    try {
                        handle.close();
                    } catch (RuntimeException e) {
                        errors.add(e);
                    }
                }
            }
            handles.clear();
        }
        if (writeBufferManager != null) {
            try {
                writeBufferManager.close();
            } catch (RuntimeException e) {
                errors.add(e);
            }
            writeBufferManager = null;
        }
        if (blockCache != null) {
            try {
                blockCache.close();
            } catch (RuntimeException e) {
                errors.add(e);
            }
            blockCache = null;
        }
        if (bloomFilter != null) {
            try {
                bloomFilter.close();
            } catch (RuntimeException e) {
                errors.add(e);
            }
            bloomFilter = null;
        }
        if (cfOptions != null) {
            try {
                cfOptions.close();
            } catch (RuntimeException e) {
                errors.add(e);
            }
            cfOptions = null;
        }
        if (dbOptions != null) {
            try {
                dbOptions.close();
            } catch (RuntimeException e) {
                errors.add(e);
            }
            dbOptions = null;
        }
        return errors;
    }

    /**
     * Build and attach the plan 369 memory-control preset: a shared LRU block
     * cache, a {@code WriteBufferManager} capping TOTAL memtable memory across
     * all column families (charged to the shared cache — the constructor has
     * already validated that a cache is configured), and an optional bloom
     * filter, wired through one {@code BlockBasedTableConfig} on the shared
     * {@link #cfOptions}. The {@code WriteBufferManager} is also registered on
     * {@link #dbOptions} (DB-level registration point).
     */
    private void applyMemoryControlPreset() {
        if (optionConfig.getBlockCacheSize() > 0) {
            this.blockCache = new org.rocksdb.LRUCache(optionConfig.getBlockCacheSize());
        }
        if (optionConfig.getWriteBufferManagerCapacity() > 0) {
            this.writeBufferManager = new org.rocksdb.WriteBufferManager(
                    optionConfig.getWriteBufferManagerCapacity(), blockCache);
            dbOptions.setWriteBufferManager(writeBufferManager);
        }
        if (optionConfig.getBloomFilterBitsPerKey() > 0) {
            this.bloomFilter = new org.rocksdb.BloomFilter(optionConfig.getBloomFilterBitsPerKey());
        }
        org.rocksdb.BlockBasedTableConfig tableConfig = new org.rocksdb.BlockBasedTableConfig();
        if (blockCache != null) {
            tableConfig.setBlockCache(blockCache);
        }
        if (bloomFilter != null) {
            tableConfig.setFilter(bloomFilter);
        }
        cfOptions.setTableFormatConfig(tableConfig);
    }

    // Test visibility for the memory-control preset wiring (cross-package).
    org.rocksdb.Cache getBlockCacheForTest() {
        return blockCache;
    }

    org.rocksdb.WriteBufferManager getWriteBufferManagerForTest() {
        return writeBufferManager;
    }

    org.rocksdb.Filter getBloomFilterForTest() {
        return bloomFilter;
    }

    /** Test visibility (cross-package): live DB options for read-back assertions. */
    DBOptions getDbOptionsForTest() {
        return dbOptions;
    }

    /** Test visibility (cross-package): live column-family options for read-back assertions. */
    ColumnFamilyOptions getCfOptionsForTest() {
        return cfOptions;
    }

    ColumnFamilyHandle getOrCreateColumnFamily(String stateName) {
        ColumnFamilyHandle handle = cfHandles.get(stateName);
        if (handle != null) {
            return handle;
        }
        try {
            ColumnFamilyDescriptor desc = new ColumnFamilyDescriptor(
                    stateName.getBytes(StandardCharsets.UTF_8), cfOptions);
            handle = db.createColumnFamily(desc);
            cfHandles.put(stateName, handle);
            return handle;
        } catch (RocksDBException e) {
            throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                    .param(ARG_DETAIL, "Failed to create column family: " + stateName);
        }
    }

    RocksDB getDb() {
        return db;
    }

    /** Test visibility (cross-package) for the metrics recorder wiring. */
    public RocksDB getDbForTest() {
        return db;
    }

    Map<String, ColumnFamilyHandle> getCfHandles() {
        return cfHandles;
    }

    /**
     * Copy entries whose key-group prefix falls inside {@code range}
     * from a read-only source RocksDB column family into this backend's
     * corresponding column family. Consumes the sortable binary prefix
     * (key-group id is the big-endian first 4 bytes of every key). Used by
     * {@link RocksDBIncrementalRestore#restoreRangeInto} to perform the real
     * SST range scan during incremental checkpoint restore.
     *
     * @param src    the read-only reconstructed source DB
     * @param srcCf  the source column family handle
     * @param cfName the column-family (state) name to write into on this backend
     * @param range  target key-group range, or {@code null} to copy the whole CF
     * @return the number of entries copied
     */
    public int copyColumnFamilyRange(RocksDB src, ColumnFamilyHandle srcCf, String cfName,
                                     KeyGroupRange range) throws RocksDBException {
        ColumnFamilyHandle dstCf = getOrCreateColumnFamily(cfName);
        int copied = 0;
        // Audit 2026-12-30 (rocksdb finding 6): restore semantics are REPLACE, matching
        // the full-JSON path (clearAllStates + states.clear()). The pre-fix incremental
        // branch only put() — a backend instance restored twice (warm re-restore without
        // process restart) resurrected entries DELETED between the two checkpoints,
        // because the range copy never touches keys the newer checkpoint no longer
        // contains. Clear the target range (whole CF when range == null) before copying.
        deleteExistingRange(dstCf, range);
        try (RocksIterator it = src.newIterator(srcCf)) {
            if (range != null) {
                byte[] startPrefix = int32BigEndian(range.getStartKeyGroup());
                byte[] endPrefix = int32BigEndian(range.getEndKeyGroup());
                for (it.seek(startPrefix); it.isValid(); it.next()) {
                    byte[] key = it.key();
                    if (compareBytes(key, endPrefix) >= 0) {
                        break;
                    }
                    int keyGroupId = readInt32BE(key, 0);
                    if (!range.contains(keyGroupId)) {
                        continue;
                    }
                    db.put(dstCf, key, it.value());
                    copied++;
                }
            } else {
                for (it.seekToFirst(); it.isValid(); it.next()) {
                    db.put(dstCf, it.key(), it.value());
                    copied++;
                }
            }
        }
        return copied;
    }

    /**
     * Audit 2026-12-30 (rocksdb finding 6): clears the destination entries the restore
     * will REPLACE — the whole column family when {@code range == null}, the key-group
     * range's entries otherwise. Key-by-key collect-then-delete (no RocksDB range-delete
     * dependency on the native build); the scan is the same cost class as the copy
     * itself and restore is an off-hot-path operation.
     */
    private void deleteExistingRange(ColumnFamilyHandle dstCf, KeyGroupRange range)
            throws RocksDBException {
        List<byte[]> doomed = new ArrayList<>();
        try (RocksIterator it = db.newIterator(dstCf)) {
            if (range != null) {
                byte[] startPrefix = int32BigEndian(range.getStartKeyGroup());
                byte[] endPrefix = int32BigEndian(range.getEndKeyGroup());
                for (it.seek(startPrefix); it.isValid(); it.next()) {
                    byte[] key = it.key();
                    if (compareBytes(key, endPrefix) >= 0) {
                        break;
                    }
                    int keyGroupId = readInt32BE(key, 0);
                    if (!range.contains(keyGroupId)) {
                        continue;
                    }
                    doomed.add(key);
                }
            } else {
                for (it.seekToFirst(); it.isValid(); it.next()) {
                    doomed.add(it.key());
                }
            }
        }
        for (byte[] key : doomed) {
            db.delete(dstCf, key);
        }
    }

    private static byte[] int32BigEndian(int value) {
        return new byte[]{
                (byte) ((value >>> 24) & 0xFF),
                (byte) ((value >>> 16) & 0xFF),
                (byte) ((value >>> 8) & 0xFF),
                (byte) (value & 0xFF)
        };
    }

    private static int readInt32BE(byte[] buf, int off) {
        return ((buf[off] & 0xFF) << 24)
                | ((buf[off + 1] & 0xFF) << 16)
                | ((buf[off + 2] & 0xFF) << 8)
                | (buf[off + 3] & 0xFF);
    }

    private static int compareBytes(byte[] a, byte[] b) {
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int cmp = Integer.compare(a[i] & 0xFF, b[i] & 0xFF);
            if (cmp != 0) return cmp;
        }
        return Integer.compare(a.length, b.length);
    }

    // ------------------------------------------------------------------------
    //  key / namespace management
    // ------------------------------------------------------------------------

    @Override
    public void setCurrentKey(K key) {
        this.currentKey = key;
        // CRA 8.44 R4-04 W-11 (C7-010; adjudication D.4): periodic sweep trigger outside
        // the checkpoint path — without this hook the ONLY automatic sweep point was
        // snapshotState(), so a checkpoint-closed or long-interval job never reclaimed
        // keys written once and never revisited (the primary TTL use case). Cost for a
        // TTL-free job or between sweeps = one boolean + one long comparison (Memory
        // backend isomorph; core file untouched). Expiry decisions keep using ttlClock.
        maybeSweepExpiredEntries();
    }

    /**
     * Time-gated automatic sweep (Memory form verbatim): at most once per
     * {@link #ttlSweepIntervalMillis} of nanotime, skipped entirely while no TTL config
     * is bound or the hook is disabled ({@code ttlSweepIntervalMillis <= 0}).
     */
    private void maybeSweepExpiredEntries() {
        if (!anyTtlBound || ttlSweepIntervalMillis <= 0) {
            return;
        }
        long now = System.nanoTime();
        if (lastTtlSweepNanos != 0
                && now - lastTtlSweepNanos < ttlSweepIntervalMillis * 1_000_000L) {
            return;
        }
        lastTtlSweepNanos = now;
        cleanupExpiredEntries();
    }

    /**
     * CRA 8.44 R4-04 W-11: minimum {@link System#nanoTime()} distance between two
     * automatic sweeps ({@link #setCurrentKey} trigger) — the Memory backend's knob
     * transplanted verbatim. {@code <= 0} disables the automatic sweep; the explicit
     * {@link #cleanupExpiredEntries()} entry point is unaffected.
     */
    public void setTtlSweepIntervalMillis(long ttlSweepIntervalMillis) {
        this.ttlSweepIntervalMillis = ttlSweepIntervalMillis;
    }

    public long getTtlSweepIntervalMillis() {
        return ttlSweepIntervalMillis;
    }

    @Override
    public K getCurrentKey() {
        return currentKey;
    }

    @Override
    public void setCurrentNamespace(String namespace) {
        this.currentNamespace = namespace != null ? namespace : DEFAULT_NAMESPACE;
    }

    @Override
    public String getCurrentNamespace() {
        return currentNamespace != null ? currentNamespace.toString() : DEFAULT_NAMESPACE;
    }

    Class<K> getKeyType() {
        return keyType;
    }

    int getShardCount() {
        return maxParallelism;
    }

    /**
     * Job-global key-group upper bound for this backend.
     */
    @Override
    public int getMaxParallelism() {
        return maxParallelism;
    }

    /**
     * Target key-group range used by the next {@link #restoreState}
     * call to perform partial (per-subtask) restore on the full-JSON path.
     */
    public void setTargetKeyGroupRange(KeyGroupRange targetKeyGroupRange) {
        this.targetKeyGroupRange = targetKeyGroupRange;
    }

    KeyGroupRange getTargetKeyGroupRange() {
        return targetKeyGroupRange;
    }

    /**
     * Compute the key-group id for {@code key} under this backend's
     * job-global {@code maxParallelism}. The result drives the sortable binary
     * prefix written by {@link RocksDBKeyEncoder#encode}.
     */
    int computeKeyGroupId(Object key) {
        if (maxParallelism <= 1) {
            return 0;
        }
        return KeyGroupAssignment.assignToKeyGroup(key, maxParallelism);
    }

    /**
     * Build the composite storage key for the current key/namespace.
     */
    byte[] buildStorageKey(Object namespace, Object rawKey) {
        return RocksDBKeyEncoder.encode(namespace, rawKey, computeKeyGroupId(rawKey));
    }

    // (currentKey, currentNamespace) -> storage-key cache. The
    // composite key was re-encoded (2x JSON + UTF-8) on EVERY state access; with
    // keyBy partitioning, consecutive records usually share the current key, so
    // caching the last encoded pair removes the dominant per-access CPU/alloc
    // cost. The cache is invalidated by any change of key or namespace (equals
    // comparison; single task-thread access, no synchronization needed).
    private transient Object cachedKey;
    private transient Object cachedNamespace;
    private transient byte[] cachedStorageKey;

    byte[] buildStorageKeyForCurrent() {
        return cachedStorageKeyFor(currentNamespace, currentKey);
    }

    /**
     * Cached encode for an EXPLICIT (namespace, key) pair — used by the
     * internal window states, which carry their own namespace while reading
     * the backend's current key. Single-slot cache sharing the same
     * invalidation contract as {@link #buildStorageKeyForCurrent()}: equals
     * comparison on both components, single task-thread access, no
     * synchronization.
     */
    byte[] cachedStorageKeyFor(Object namespace, Object key) {
        if (cachedStorageKey != null
                && java.util.Objects.equals(key, cachedKey)
                && java.util.Objects.equals(namespace, cachedNamespace)) {
            return cachedStorageKey;
        }
        byte[] built = buildStorageKey(namespace, key);
        this.cachedKey = key;
        this.cachedNamespace = namespace;
        this.cachedStorageKey = built;
        return built;
    }

    // ------------------------------------------------------------------------
    //  schema verification (mirrors MemoryKeyedStateBackend)
    // ------------------------------------------------------------------------

    private void registerStateType(String name, Class<?> type) {
        Class<?> existing = stateTypes.get(name);
        if (existing != null && !existing.equals(type)) {
            throw new StreamException(ERR_STREAM_TYPE_MISMATCH)
                    .param(ARG_STATE_NAME, name)
                    .param(ARG_EXPECTED_TYPE, existing.getName())
                    .param(ARG_ACTUAL_TYPE, type.getName());
        }
        stateTypes.put(name, type);
    }

    private void verifySchemaCompatibility(String stateName, String stateType,
                                           StateDescriptor<?> currentDescriptor,
                                           MigratableKeyedState restoredState) {
        if (restoredState == null) {
            return;
        }
        StateDescriptor<?> restoredDescriptor = restoredState.getMigrationDescriptor();
        SerializerFingerprint currentFp = StateSchemaResolver.fromDescriptor(stateType, currentDescriptor);
        SerializerFingerprint restoredFp = StateSchemaResolver.fromDescriptor(stateType, restoredDescriptor);
        if (!StateSchemaResolver.fingerprintsCompatible(currentFp, restoredFp)) {
            StateMigrationFunction<?, ?> migration = StateSchemaResolver.findMigration(
                    migrationRegistry, stateName, restoredFp, currentFp);
            if (migration != null) {
                restoredState.applyMigration(migration);
                restoredState.replaceDescriptor(currentDescriptor);
                return;
            }
            throw new StreamException(ERR_STREAM_STATE_SCHEMA_MISMATCH)
                    .param(ARG_STATE_NAME, stateName)
                    .param(ARG_EXPECTED_CHECKSUM, currentFp.getSchemaChecksum())
                    .param(ARG_ACTUAL_CHECKSUM, restoredFp.getSchemaChecksum());
        }
    }

    /**
     * Inject the migration registry so that {@link #verifySchemaCompatibility}
     * can resolve registered {@link StateMigrationFunction}s on checksum mismatch.
     */
    public void setMigrationRegistry(StateMigrationRegistry migrationRegistry) {
        this.migrationRegistry = migrationRegistry;
    }

    // ------------------------------------------------------------------------
    //  state registration
    // ------------------------------------------------------------------------

    /**
     * Single lazy create-or-verify step behind all
     * eight {@code getXxxState} overloads. On miss: resolve the column family,
     * create via {@code creator}, register the state's public interface type
     * and cache. On hit: run the schema-compatibility verification
     * (with migration).
     *
     * <p>plan 2511 C5-002 (dual-path migration invariant): on miss the backend
     * first consults {@link #restoredSchemas} — schema headers recorded by an
     * INCREMENTAL checkpoint restore. A checksum mismatch without a registered
     * migration fails fast with {@code ERR_STREAM_STATE_SCHEMA_MISMATCH} (same
     * judgment as the full-JSON path); with a registered migration the state is
     * created with the RESTORED descriptor, migrated entry-by-entry, then its
     * descriptor is swapped to the current one (idempotency invariant).
     */
    @SuppressWarnings("unchecked")
    private <S> S getOrCreateState(StateDescriptor<?> descriptor, String schemaStateType,
                                   Class<?> registeredInterface,
                                   java.util.function.BiFunction<StateDescriptor<?>, ColumnFamilyHandle, Object> creator) {
        String name = descriptor.getName();
        Object existing = states.get(name);
        if (existing == null) {
            StateDescriptor<?> createDescriptor = descriptor;
            StateMigrationFunction<?, ?> pendingMigration = null;
            RestoredSchema restored = restoredSchemas.remove(name);
            if (restored != null) {
                if (!restored.stateType().equals(schemaStateType)) {
                    throw new StreamException(ERR_STREAM_TYPE_MISMATCH)
                            .param(ARG_STATE_NAME, name)
                            .param(ARG_EXPECTED_TYPE, restored.stateType())
                            .param(ARG_ACTUAL_TYPE, schemaStateType);
                }
                SerializerFingerprint currentFp =
                        StateSchemaResolver.fromDescriptor(schemaStateType, descriptor);
                SerializerFingerprint restoredFp =
                        StateSchemaResolver.fromDescriptor(schemaStateType, restored.descriptor());
                if (!StateSchemaResolver.fingerprintsCompatible(currentFp, restoredFp)) {
                    StateMigrationFunction<?, ?> migration = StateSchemaResolver.findMigration(
                            migrationRegistry, name, restoredFp, currentFp);
                    if (migration == null) {
                        throw new StreamException(ERR_STREAM_STATE_SCHEMA_MISMATCH)
                                .param(ARG_STATE_NAME, name)
                                .param(ARG_EXPECTED_CHECKSUM, currentFp.getSchemaChecksum())
                                .param(ARG_ACTUAL_CHECKSUM, restoredFp.getSchemaChecksum());
                    }
                    // Create with the restored (old) descriptor so the migration
                    // reads stored values in their original serializer, then swap
                    // to the current descriptor after the migration applies.
                    createDescriptor = restored.descriptor();
                    pendingMigration = migration;
                }
            }
            ColumnFamilyHandle cf = getOrCreateColumnFamily(name);
            Object state = creator.apply(createDescriptor, cf);
            if (pendingMigration != null) {
                MigratableKeyedState migratable = (MigratableKeyedState) state;
                migratable.applyMigration(pendingMigration);
                migratable.replaceDescriptor(descriptor);
            }
            registerStateType(name, registeredInterface);
            states.put(name, state);
            return (S) state;
        }
        verifySchemaCompatibility(name, schemaStateType, descriptor, (MigratableKeyedState) existing);
        return (S) existing;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> ValueState<T> getState(ValueStateDescriptor<T> stateProperties) {
        ValueState<T> state = getOrCreateState(stateProperties, StateSchemaResolver.STATE_TYPE_VALUE,
                ValueState.class, (d, cf) -> new RocksDBValueState<>(this, cf, (ValueStateDescriptor<T>) d));
        applyTtl(state, stateProperties);
        return state;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <UK, UV> MapState<UK, UV> getMapState(MapStateDescriptor<UK, UV> stateProperties) {
        MapState<UK, UV> state = getOrCreateState(stateProperties, StateSchemaResolver.STATE_TYPE_MAP,
                MapState.class, (d, cf) -> new RocksDBMapState<>(this, cf, (MapStateDescriptor<UK, UV>) d));
        applyTtl(state, stateProperties);
        return state;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> ListState<T> getListState(ListStateDescriptor<T> stateProperties) {
        ListState<T> state = getOrCreateState(stateProperties, StateSchemaResolver.STATE_TYPE_LIST,
                ListState.class, (d, cf) -> new RocksDBListState<>(this, cf, (ListStateDescriptor<T>) d));
        applyTtl(state, stateProperties);
        return state;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> ReducingState<T> getReducingState(ReducingStateDescriptor<T> stateProperties) {
        ReducingState<T> state = getOrCreateState(stateProperties, StateSchemaResolver.STATE_TYPE_REDUCING,
                ReducingState.class, (d, cf) -> new RocksDBReducingState<>(this, cf, (ReducingStateDescriptor<T>) d));
        applyTtl(state, stateProperties);
        return state;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <IN, ACC, OUT> AggregatingState<IN, OUT> getAggregatingState(
            AggregatingStateDescriptor<IN, ACC, OUT> stateProperties) {
        AggregatingState<IN, OUT> state = getOrCreateState(stateProperties, StateSchemaResolver.STATE_TYPE_AGGREGATING,
                AggregatingState.class,
                (d, cf) -> new RocksDBAggregatingState<>(this, cf, (AggregatingStateDescriptor<IN, ACC, OUT>) d));
        applyTtl(state, stateProperties);
        return state;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <N, IN> InternalAppendingState<K, N, IN, IN, IN> getInternalAppendingState(
            ReducingStateDescriptor<IN> descriptor) {
        InternalAppendingState<K, N, IN, IN, IN> state =
                getOrCreateState(descriptor, StateSchemaResolver.STATE_TYPE_APPENDING,
                        InternalAppendingState.class,
                        (d, cf) -> new RocksDBInternalAppendingState<>(this, cf, (ReducingStateDescriptor<IN>) d));
        applyTtl(state, descriptor);
        return state;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <N, IN, ACC, OUT> InternalAppendingState<K, N, IN, ACC, OUT> getInternalAppendingState(
            AggregatingStateDescriptor<IN, ACC, OUT> descriptor) {
        InternalAppendingState<K, N, IN, ACC, OUT> state =
                getOrCreateState(descriptor, StateSchemaResolver.STATE_TYPE_INTERNAL_AGGREGATING,
                        InternalAppendingState.class,
                        (d, cf) -> new RocksDBInternalAggregatingState<>(this, cf,
                                (AggregatingStateDescriptor<IN, ACC, OUT>) d));
        applyTtl(state, descriptor);
        return state;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <N, T> InternalListState<K, N, T> getInternalListState(ListStateDescriptor<T> descriptor) {
        InternalListState<K, N, T> state =
                getOrCreateState(descriptor, StateSchemaResolver.STATE_TYPE_INTERNAL_LIST,
                        InternalListState.class,
                        (d, cf) -> new RocksDBInternalListState<>(this, cf, (ListStateDescriptor<T>) d));
        applyTtl(state, descriptor);
        return state;
    }

    // ------------------------------------------------------------------------
    //  snapshot / restore (Phase 3)
    // ------------------------------------------------------------------------

    Map<String, Object> getStates() {
        return states;
    }

    Map<String, Class<?>> getStateTypes() {
        return stateTypes;
    }

    void putRestoredDescriptor(String name, StateDescriptor<?> descriptor) {
        restoredDescriptors.put(name, descriptor);
    }

    public void setTtlTimeProvider(TtlTimeProvider ttlClock) {
        this.ttlClock = ttlClock != null ? ttlClock : SystemTtlTimeProvider.INSTANCE;
    }

    /**
     * Centralized TTL binding. Called from every {@code getState(...)} overload after the
     * lazy-create-or-verify step. When the live descriptor carries an enabled
     * {@link StateTtlConfig}, a fresh {@link TtlContext} is bound to the state object. This
     * covers both the freshly-created path and the restored path (rebinding TTL after
     * restore): restored entries have a storage value but no sidecar timestamp, and are
     * granted a fresh TTL window on first access by {@link TtlContext#grantFreshWindow}.
     */
    private void applyTtl(Object stateObj, StateDescriptor<?> descriptor) {
        if (!(stateObj instanceof RocksDbTtlAware)) {
            return;
        }
        StateTtlConfig cfg = descriptor.getTtlConfig();
        if (!cfg.isEnabled()) {
            return;
        }
        RocksDbTtlAware aware = (RocksDbTtlAware) stateObj;
        TtlContext<ByteBuffer> existing = aware.ttlContext();
        if (existing != null && existing.getConfig().equals(cfg)) {
            // Repeated getState(...) with an unchanged TTL config must keep the
            // accumulated sidecar timestamps: rebinding a fresh context here would
            // silently reset every entry's TTL window.
            return;
        }
        aware.bindTtl(new TtlContext<>(cfg, ttlClock));
        // W-11 (CRA 8.44 R4-04; adjudication D.4, MN-7 anchor): after the successful
        // bind, open the sweep gate — one boolean compare on the hot path afterwards.
        this.anyTtlBound = true;
    }

    /**
     * Delete every key in {@code cf} that starts with {@code prefixBytes}. Used by TTL
     * eviction for {@code MapState} (whose TTL unit is the whole map keyed by the base
     * composite key, while individual map entries append a map-key suffix).
     */
    void deleteByPrefix(ColumnFamilyHandle cf, byte[] prefixBytes) {
        List<byte[]> toDelete = new ArrayList<>();
        try (RocksIterator it = db.newIterator(cf)) {
            it.seek(prefixBytes);
            while (it.isValid()) {
                byte[] fullKey = it.key();
                if (!startsWith(fullKey, prefixBytes)) {
                    break;
                }
                toDelete.add(fullKey);
                it.next();
            }
        }
        try {
            for (byte[] k : toDelete) {
                db.delete(cf, k);
            }
        } catch (RocksDBException e) {
            throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                    .param(ARG_DETAIL, "Failed to delete by prefix for TTL eviction");
        }
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Background cleanup: for every TTL-enabled state, sweep the sidecar for expired
     * timestamps and delete the corresponding RocksDB entries (single-key delete for
     * scalar/list/accumulator states; prefix delete for {@code MapState}). Returns the
     * total number of expired base keys reclaimed. This is the pure-Java substitute for a
     * RocksDB compaction filter — the {@code rocksdbjni} binding does not expose a
     * pure-Java compaction-filter callback (see
     * {@code ai-dev/design/nop-stream/state-management-design.md} TTL section).
     *
     * <p>ST-12 (plan 369): the sidecar sweep is
     * {@link TtlContext#sweepExpired(java.util.function.Consumer)} — a single
     * iterator-remove pass over the live timestamp map (no full-table copy, no
     * CME). Per key, the RocksDB delete runs BEFORE the sidecar timestamp is
     * removed, so a failed delete keeps its timestamp and is retried by the
     * next sweep.
     */
    public int cleanupExpiredEntries() {
        int total = 0;
        for (Object stateObj : states.values()) {
            if (!(stateObj instanceof RocksDbTtlAware)) {
                continue;
            }
            TtlContext<ByteBuffer> ctx = ((RocksDbTtlAware) stateObj).ttlContext();
            if (ctx == null || !ctx.isEnabled()) {
                continue;
            }
            ColumnFamilyHandle cf = ((RocksDbTtlAware) stateObj).cfHandle();
            total += ctx.sweepExpired(baseKeyBuf -> {
                byte[] baseBytes = new byte[baseKeyBuf.remaining()];
                baseKeyBuf.duplicate().get(baseBytes);
                if (stateObj instanceof RocksDBMapState) {
                    deleteByPrefix(cf, baseBytes);
                } else {
                    try {
                        db.delete(cf, baseBytes);
                    } catch (RocksDBException e) {
                        throw new StreamException(ERR_STREAM_STATE_ERROR, e)
                                .param(ARG_DETAIL, "Failed to delete expired entry during sweep");
                    }
                }
            });
        }
        return total;
    }

    @Override
    public StateSnapshot snapshotState() throws Exception {
        if (incrementalCheckpointEnabled) {
            // Reclaim expired entries before producing any checkpoint so neither the full
            // scan nor the incremental SST path persists state that should already be gone.
            cleanupExpiredEntries();
            return snapshotIncremental();
        }
        cleanupExpiredEntries();
        // plan 2511 C5-002 (adjudication ⑤): the opt-in full JSON path materializes
        // every entry as a heap object graph. Above the configured bound, fail typed
        // with guidance instead of OOMing the task at checkpoint time.
        long maxEntries = snapshotMaterializeMaxEntries;
        if (maxEntries > 0) {
            long entries = RocksDBSnapshotSerDe.countSnapshotEntries(this);
            if (entries > maxEntries) {
                throw new StreamException(ERR_STREAM_STATE_ERROR)
                        .param(ARG_DETAIL, "Full-scan checkpoint materializes " + entries
                                + " entries, above nop.stream.rocksdb.snapshot-materialize-max-entries="
                                + maxEntries + " — enable the incremental checkpoint path "
                                + "(setIncrementalCheckpointEnabled(true)) or explicitly raise/disable "
                                + "the bound (setSnapshotMaterializeMaxEntries) at your own risk");
            }
        }
        return RocksDBSnapshotSerDe.snapshotState(this);
    }

    /**
     * Incremental snapshot: create a native RocksDB checkpoint, content-address
     * the SST files, and embed the {@link IncrementalSnapshotResult} into a
     * {@link StateSnapshot} under {@link IncrementalSnapshotResult#MARKER_KEY}. The
     * registry registration and EpochManifest segments building happen
     * coordinator-side; the task side only produces raw handles.
     */
    private StateSnapshot snapshotIncremental() throws Exception {
        if (db == null) {
            throw new StreamException(ERR_STREAM_STATE_ERROR)
                    .param(ARG_DETAIL, "RocksDB instance is null; incremental snapshot unavailable");
        }
        RocksDBIncrementalSnapshotStrategy strategy = ensureIncrementalStrategy();
        Path baseDir = Paths.get(checkpointBaseDir != null ? checkpointBaseDir : (dbPath + "-checkpoints"));
        long cpId = incrementalSnapshotIdCounter.incrementAndGet();
        IncrementalSnapshotResult result = strategy.doSnapshot(db, baseDir, cpId);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put(IncrementalSnapshotResult.MARKER_KEY, result);
        // Stamp the binary key-layout version so the incremental
        // restore path can fail-fast on SST files produced by the legacy
        // encoder (whose shard-id was not a sortable key-group prefix).
        data.put(RocksDBKeyEncoder.KEY_LAYOUT_VERSION_FIELD, RocksDBKeyEncoder.KEY_LAYOUT_VERSION);
        if (keyType != null) {
            data.put("keyType", keyType.getName());
        }
        // plan 2511 C5-002 (dual-path migration invariant): embed the per-state
        // schema headers (stateType/valueType/schemaChecksum/...) so the
        // incremental restore path can run the same migration-registry /
        // ERR_STREAM_STATE_SCHEMA_MISMATCH verification the full-JSON path
        // performs from the materialized state headers.
        data.put("schemas", RocksDBSnapshotSerDe.snapshotStateSchemas(this));
        return new StateSnapshot(data);
    }

    public boolean isIncrementalCheckpointEnabled() {
        return incrementalCheckpointEnabled;
    }

    public void setIncrementalCheckpointEnabled(boolean incrementalCheckpointEnabled) {
        this.incrementalCheckpointEnabled = incrementalCheckpointEnabled;
    }

    public String getCheckpointBaseDir() {
        return checkpointBaseDir;
    }

    public void setCheckpointBaseDir(String checkpointBaseDir) {
        this.checkpointBaseDir = checkpointBaseDir;
    }

    /**
     * Full-scan opt-out materialize bound (plan 2511 C5-002). {@code <= 0}
     * disables the guard.
     */
    public long getSnapshotMaterializeMaxEntries() {
        return snapshotMaterializeMaxEntries;
    }

    public void setSnapshotMaterializeMaxEntries(long snapshotMaterializeMaxEntries) {
        this.snapshotMaterializeMaxEntries = snapshotMaterializeMaxEntries;
    }

    /**
     * CRA 8.43 R4-03 W-09 (C8-013, adjudication D.2): SST checksum policy for
     * the incremental path — {@code new-only} (default) hashes only new or
     * size-changed SST files and reuses previous hashes (SST immutability
     * contract), turning the default path's checksum cost from O(total SST
     * volume) into O(increment); {@code full} is the opt-out per-checkpoint
     * full re-verification tier. Changing the policy resets the reuse index
     * (the next checkpoint re-hashes from scratch under the new policy).
     */
    private String snapshotHashPolicy = NopStreamRocksdbConfigs.SNAPSHOT_HASH_POLICY.get();

    /**
     * CRA 8.43 R4-03 W-09: backend-held incremental strategy instance so the
     * SST hash-reuse index persists across checkpoints (fresh open &rarr;
     * empty index &rarr; first checkpoint full-hashes; restore &rarr; seeded
     * from the snapshot's handle list).
     */
    private RocksDBIncrementalSnapshotStrategy incrementalStrategy;

    public String getSnapshotHashPolicy() {
        return snapshotHashPolicy;
    }

    public void setSnapshotHashPolicy(String snapshotHashPolicy) {
        this.snapshotHashPolicy = snapshotHashPolicy;
        this.incrementalStrategy = null;
    }

    /** Lazily create the persistent incremental strategy under the current hash policy. */
    private RocksDBIncrementalSnapshotStrategy ensureIncrementalStrategy() {
        if (incrementalStrategy == null) {
            incrementalStrategy = new RocksDBIncrementalSnapshotStrategy(snapshotHashPolicy);
        }
        return incrementalStrategy;
    }

    @Override
    public void restoreState(StateSnapshot snapshot) throws Exception {
        if (snapshot != null && !snapshot.isEmpty()) {
            Object marker = snapshot.getStateData().get(IncrementalSnapshotResult.MARKER_KEY);
            if (marker instanceof IncrementalSnapshotResult) {
                // Incremental SST bytes carry the binary key layout, so fail-fast
                // on legacy/absent keyLayoutVersion before restoreIncremental scans
                // SST files with the wrong byte-range assumption (silent data loss).
                RocksDBKeyEncoder.verifyKeyLayoutVersion(snapshot.getStateData(), true);
                restoredSchemas.clear();
                restoreIncremental((IncrementalSnapshotResult) marker);
                registerRestoredSchemasQuietly(snapshot);
                return;
            }
            if (marker instanceof Map) {
                // JSON-deserialized form: reconstruct an IncrementalSnapshotResult.
                @SuppressWarnings("unchecked")
                IncrementalSnapshotResult result = io.nop.core.reflect.bean.BeanTool
                        .buildBean(marker, IncrementalSnapshotResult.class);
                if (result != null && result.getNonSstDir() != null) {
                    // Same strict key-layout fail-fast as the typed-marker branch:
                    // the reconstructed result still consumes layout-sensitive SSTs.
                    RocksDBKeyEncoder.verifyKeyLayoutVersion(snapshot.getStateData(), true);
                    restoredSchemas.clear();
                    restoreIncremental(result);
                    registerRestoredSchemasQuietly(snapshot);
                    return;
                }
                if (result != null) {
                    // A JSON round trip that lost the payload fields (e.g. a marker
                    // reconstructed with all-null fields) is NOT a usable incremental
                    // checkpoint: falling through to the full-JSON path would silently
                    // restore nothing — fail fast instead (no-silent-skip rule 24).
                    throw new StreamException(ERR_STREAM_STATE_ERROR)
                            .param(ARG_DETAIL, "Snapshot carries an incremental checkpoint marker whose "
                                    + "payload could not be reconstructed (nonSstDir is null) — the "
                                    + "checkpoint body was truncated or written by an incompatible format");
                }
            }
            if (marker != null) {
                // A present-but-unusable incremental marker must fail fast: falling
                // through to the full-JSON path would silently restore nothing (the
                // snapshot carries no "states" map) — silent state loss.
                throw new StreamException(ERR_STREAM_STATE_ERROR)
                        .param(ARG_DETAIL, "Snapshot carries an incremental checkpoint marker of type "
                                + marker.getClass().getName()
                                + " that is neither an IncrementalSnapshotResult nor a reconstructable map");
            }
        }
        // Full-JSON restore supersedes any previously registered incremental
        // schema headers (the SerDe re-materializes state objects with their own
        // restored descriptors).
        restoredSchemas.clear();
        RocksDBSnapshotSerDe.restoreState(this, snapshot);
    }

    /**
     * plan 2511 C5-002 (dual-path migration invariant): after a successful
     * incremental range restore, register the snapshot's per-state schema
     * headers so the first live {@code getXxxState(...)} runs the same
     * migration-registry / fail-fast verification the full-JSON restore path
     * performs at state-materialization time. Legacy incremental snapshots
     * without a {@code schemas} header are tolerated (verification is then
     * structurally impossible) — new checkpoints always embed it.
     */
    private void registerRestoredSchemasQuietly(StateSnapshot snapshot) throws Exception {
        RocksDBSnapshotSerDe.registerRestoredSchemas(this, snapshot.getStateData());
    }

    @Override
    public void registerRestoreAggregateFunction(String stateName,
                                                 AggregateFunction<?, ?, ?> function) {
        if (stateName == null || function == null) {
            return;
        }
        restoreAggregateFunctions.put(stateName, function);
    }

    @Override
    public AggregateFunction<?, ?, ?> getRestoreAggregateFunction(String stateName) {
        return restoreAggregateFunctions.get(stateName);
    }

    /**
     * Real key-group range restore from an incremental checkpoint.
     * Reconstructs the content-addressed SST set into a temp RocksDB
     * directory and copies only the entries whose key-group prefix falls inside the
     * backend's {@link #targetKeyGroupRange} (or the whole DB when the range is null).
     *
     * <p>Fail-fast: if no {@link ISegmentStore} is configured the restore cannot locate
     * the shared SST files, so it throws rather than silently degrading to a full-JSON
     * restore (which would both ignore the range and produce an empty state).
     */
    private void restoreIncremental(IncrementalSnapshotResult result) throws Exception {
        if (segmentStore == null) {
            throw new StreamException(ERR_STREAM_STATE_ERROR)
                    .param(ARG_DETAIL, "Incremental checkpoint restore requires an ISegmentStore to resolve "
                            + "content-addressed SST files, but none is configured on the RocksDB backend. "
                            + "Configure setSegmentStore(...) before restore, or use the full-snapshot path.");
        }
        Path baseDir = Paths.get(checkpointBaseDir != null ? checkpointBaseDir : (dbPath + "-restore"));
        Files.createDirectories(baseDir);
        // CRA 8.44 R4-04 W-10 (C7-003; adjudication D.3): sweep stale restore dirs left
        // by OLDER failed restores before the new reconstruction starts. The id window
        // is STRICTLY BELOW the current restore id — the same id is owned by
        // restoreRangeInto's own pre-clean, and ids >= current are conservatively kept
        // (cross-deployment rollback; they self-heal once the restore id moves past
        // them). Sweep failures are WARN-only (fail-safe: conservative, nothing deleted).
        sweepStaleRestoreRangeDirs(baseDir, result.getCheckpointId());
        int copied = RocksDBIncrementalRestore.restoreRangeInto(
                this, result, segmentStore, targetKeyGroupRange, baseDir);
        // CRA 8.43 R4-03 W-09: seed the SST hash-reuse index from the restored
        // snapshot's handle list so the first post-restore checkpoint reuses
        // previous hashes for unchanged files (new-only policy).
        ensureIncrementalStrategy().seedIndexFromHandles(result.getSstHandles());
        LOG.debug("Incremental range restore copied {} entries into RocksDB at {}", copied, dbPath);
    }

    /**
     * CRA 8.44 R4-04 W-10 (C7-003): deletes every {@code rocksdb-restore-range-{id}}
     * directory under {@code baseDir} whose id is strictly below {@code currentRestoreId}
     * (each one is a full-size partial reconstruction left by an older failed restore —
     * nothing else scans this name pattern). WARN-only on failure: the sweep must never
     * block the recovery chain it serves.
     */
    private static void sweepStaleRestoreRangeDirs(Path baseDir, long currentRestoreId) {
        try (var children = Files.list(baseDir)) {
            for (Path child : (Iterable<Path>) children::iterator) {
                if (!Files.isDirectory(child)) {
                    continue;
                }
                String name = child.getFileName().toString();
                if (!name.startsWith("rocksdb-restore-range-")) {
                    continue;
                }
                String digits = name.substring("rocksdb-restore-range-".length());
                long staleId;
                try {
                    staleId = Long.parseLong(digits);
                } catch (NumberFormatException e) {
                    continue;
                }
                if (staleId < currentRestoreId) {
                    LOG.info("Sweeping stale incremental-restore dir {} (id {} < restore id {})",
                            child, staleId, currentRestoreId);
                    deleteRecursivelyQuietly(child);
                }
            }
        } catch (Exception e) {
            LOG.warn("Failed to sweep stale restore-range dirs under {} (fail-safe: nothing "
                    + "deleted; the next restore retries the sweep)", baseDir, e);
        }
    }

    private static void deleteRecursivelyQuietly(Path dir) {
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException e) {
                            LOG.warn("Failed to delete stale restore file {}", p, e);
                        }
                    });
        } catch (IOException e) {
            LOG.warn("Failed to walk stale restore dir {}", dir, e);
        }
    }

    /**
     * Content-addressed segment store used by {@link #restoreState} to resolve
     * shared SST files when restoring an incremental checkpoint. Optional: when unset,
     * an incremental checkpoint restore fails fast (no silent full-JSON fallback).
     */
    private ISegmentStore segmentStore;

    public void setSegmentStore(ISegmentStore segmentStore) {
        this.segmentStore = segmentStore;
    }

    public ISegmentStore getSegmentStore() {
        return segmentStore;
    }

    // ------------------------------------------------------------------------
    //  close
    // ------------------------------------------------------------------------

    @Override
    public void close() {
        // Robust close: every native handle is closed even when an earlier
        // close fails; the first
        // failure is rethrown with the rest attached as suppressed exceptions.
        List<RuntimeException> errors = new ArrayList<>();
        // Detach the metrics gauges from the native handle
        // BEFORE closing it — a later scrape reading getAggregatedLongProperty
        // on a closed handle SIGSEGVs in native code. close() is ordered ahead
        // of every native close below.
        if (metricsRecorder != null) {
            metricsRecorder.close();
        }
        if (cfHandles != null) {
            for (ColumnFamilyHandle handle : cfHandles.values()) {
                if (handle != null) {
                    try {
                        handle.close();
                    } catch (RuntimeException e) {
                        errors.add(e);
                    }
                }
            }
            cfHandles.clear();
        }
        if (defaultCF != null) {
            try {
                defaultCF.close();
            } catch (RuntimeException e) {
                errors.add(e);
            }
            defaultCF = null;
        }
        if (db != null) {
            try {
                db.close();
            } catch (RuntimeException e) {
                errors.add(e);
            }
            db = null;
        }
        // Plan 369 memory-control preset handles: the db references them, so
        // they close AFTER db (WriteBufferManager, then the cache it charges,
        // then the table filter), each failure collected as suppressed.
        if (writeBufferManager != null) {
            try {
                writeBufferManager.close();
            } catch (RuntimeException e) {
                errors.add(e);
            }
            writeBufferManager = null;
        }
        if (blockCache != null) {
            try {
                blockCache.close();
            } catch (RuntimeException e) {
                errors.add(e);
            }
            blockCache = null;
        }
        if (bloomFilter != null) {
            try {
                bloomFilter.close();
            } catch (RuntimeException e) {
                errors.add(e);
            }
            bloomFilter = null;
        }
        if (cfOptions != null) {
            try {
                cfOptions.close();
            } catch (RuntimeException e) {
                errors.add(e);
            }
        }
        if (dbOptions != null) {
            try {
                dbOptions.close();
            } catch (RuntimeException e) {
                errors.add(e);
            }
        }
        if (onCloseCallback != null) {
            Runnable cb = onCloseCallback;
            onCloseCallback = null;
            try {
                cb.run();
            } catch (RuntimeException e) {
                errors.add(e);
            }
        }
        if (!errors.isEmpty()) {
            RuntimeException first = errors.get(0);
            for (int i = 1; i < errors.size(); i++) {
                first.addSuppressed(errors.get(i));
            }
            throw first;
        }
    }
}
