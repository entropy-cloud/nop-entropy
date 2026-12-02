/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.rocksdb;

import io.nop.stream.core.common.state.backend.IKeyedStateBackend;
import io.nop.stream.core.common.state.backend.IOperatorStateBackend;
import io.nop.stream.core.common.state.backend.IStateBackend;
import io.nop.stream.core.common.state.backend.memory.MemoryOperatorStateBackend;
import io.nop.stream.core.common.state.shard.KeyGroup;
import io.nop.stream.core.exceptions.StreamException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Serializable;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;

/**
 * RocksDB state backend. All keyed state is stored in off-heap RocksDB
 * column families, allowing the working set to exceed the JVM heap.
 *
 * <p>Snapshot/restore produces a {@link io.nop.stream.core.common.state.backend.StateSnapshot}
 * that is byte-compatible with {@code MemoryKeyedStateBackend}, so checkpoints
 * are interchangeable across backends.
 *
 * <p>Operator state reuses {@code MemoryOperatorStateBackend} (operator state
 * is small and not the target of off-heap storage).
 *
 * <p>Stage 34：{@code shardCount} 参数语义已迁移为 job-global {@code maxParallelism}
 * （key-group 上界，默认 {@link KeyGroup#DEFAULT_MAX_PARALLELISM}）。
 */
public class RocksDBStateBackend implements IStateBackend, Serializable {

    private static final long serialVersionUID = 1L;

    private static final Logger LOG = LoggerFactory.getLogger(RocksDBStateBackend.class);

    /** Matches ONLY derived per-instance directories ({@code inst-0}, {@code inst-1}, ...). */
    private static final Pattern INST_DIR_PATTERN = Pattern.compile("^inst-\\d+$");

    /**
     * Process-wide set of normalized {@code inst-N} directories currently owned
     * by a live {@link RocksDBKeyedStateBackend} in this JVM. Prevents startup
     * cleanup from touching (or opening/closing the POSIX fcntl {@code LOCK}
     * file of) an active in-process backend, and allows concurrent factories on
     * the same {@code dbPath} to claim distinct {@code inst-N} slots without
     * LOCK collision.
     */
    private static final Set<Path> ACTIVE_INSTANCE_DIRS = ConcurrentHashMap.newKeySet();

    private final String dbPath;
    private final int maxParallelism;
    private final RocksDBOptionConfig optionConfig;

    /**
     * plan 2511 C5-002 (engine checkpoint-mode coherence): explicit snapshot-form
     * pin propagated to every created keyed backend. {@code null} = follow the
     * keyed backend's own default (incremental, per C5-002 adjudication 5).
     */
    private Boolean incrementalCheckpointEnabled;

    /**
     * Create a RocksDB state backend.
     *
     * @param dbPath         directory for the RocksDB database
     * @param maxParallelism job-global key-group upper bound (&ge; 1); when &gt; 1,
     *                       keys are routed to key-groups via a stable hash.
     *                       Replaces the legacy {@code shardCount} parameter.
     * @param optionConfig   tuning options (may be null for defaults)
     */
    public RocksDBStateBackend(String dbPath, int maxParallelism, RocksDBOptionConfig optionConfig) {
        if (maxParallelism < 1) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_ARG_NAME, "maxParallelism")
                    .param(ARG_DETAIL, "must be at least 1");
        }
        this.dbPath = dbPath;
        this.maxParallelism = maxParallelism;
        this.optionConfig = optionConfig != null ? optionConfig : new RocksDBOptionConfig();
    }

    public RocksDBStateBackend(String dbPath, int maxParallelism) {
        this(dbPath, maxParallelism, null);
    }

    /**
     * Convenience constructor. R5 KR-3c: defaults to the platform key-group
     * bound ({@link KeyGroup#DEFAULT_MAX_PARALLELISM}) — the previous M=1
     * default made any parallelism&gt;1 keyBy illegal with a first-record
     * failure far from the misconfiguration. Keyed jobs may still pass an
     * explicit M.
     */
    public RocksDBStateBackend(String dbPath) {
        // R5 KR-3c: default to the platform-wide key-group bound so keyBy
        // jobs constructed with this convenience constructor get rescale
        // capacity instead of a first-record failure (M=1 makes any
        // parallelism > 1 keyBy illegal). Existing non-keyed users are
        // unaffected; keyed jobs should still pass M explicitly.
        this(dbPath, io.nop.stream.core.common.state.shard.KeyGroup.DEFAULT_MAX_PARALLELISM, null);
    }

    @Override
    public String getName() {
        return "RocksDBStateBackend";
    }

    public String getDbPath() {
        return dbPath;
    }

    /**
     * Stage 34: job-global key-group upper bound for this backend.
     */
    public int getMaxParallelism() {
        return maxParallelism;
    }

    public RocksDBOptionConfig getOptionConfig() {
        return optionConfig;
    }

    /**
     * AR-3 / REG-9 fix: every created keyed backend derives its OWN RocksDB
     * subdirectory ({@code <dbPath>/inst-<n>}, including {@code inst-0} for
     * slot 0). Uniform derivation avoids mixing slot 0's SST/MANIFEST/LOCK
     * files into the bare {@code dbPath} root alongside {@code inst-1+}.
     *
     * <p>On the first open of a factory instance, orphaned {@code inst-<n>}
     * directories under {@code dbPath} that are neither active in this JVM nor
     * externally locked are reclaimed so restarts neither accumulate stale
     * directories nor silently inherit pre-restart local state.
     */
    @Override
    public <K> IKeyedStateBackend<K> createKeyedStateBackend(Class<K> keyType) {
        if (startupCleaned().compareAndSet(false, true)) {
            cleanupOrphanedInstanceDirs();
        }
        Path instancePath = claimInstanceDir();
        RocksDBKeyedStateBackend<K> backend;
        try {
            backend = new RocksDBKeyedStateBackend<>(
                    instancePath.toString(), keyType, maxParallelism, optionConfig);
        } catch (Throwable t) {
            ACTIVE_INSTANCE_DIRS.remove(instancePath);
            throw t;
        }
        backend.setOnCloseCallback(() -> ACTIVE_INSTANCE_DIRS.remove(instancePath));
        if (incrementalCheckpointEnabled != null) {
            backend.setIncrementalCheckpointEnabled(incrementalCheckpointEnabled);
        }
        return backend;
    }

    private Path claimInstanceDir() {
        AtomicInteger counter = backendCounter();
        for (;;) {
            int slot = counter.getAndIncrement();
            Path candidate = Path.of(dbPath, "inst-" + slot).toAbsolutePath().normalize();
            if (ACTIVE_INSTANCE_DIRS.add(candidate)) {
                return candidate;
            }
        }
    }

    /**
     * REG-9 startup cleanup: reclaims orphaned {@code inst-<digits>} directories
     * under {@code dbPath} that can be safely proven unowned:
     * <ol>
     *   <li>Name must match {@code ^inst-\d+$} (user files and non-slot dirs are
     *       never touched).</li>
     *   <li>Must NOT be in {@link #ACTIVE_INSTANCE_DIRS} (protects live in-JVM
     *       backends and avoids opening/closing their POSIX fcntl LOCK fd).</li>
     *   <li>If a {@code LOCK} file exists, a non-blocking exclusive
     *       {@link FileChannel#tryLock()} must succeed (protects live backends
     *       held by another OS process).</li>
     * </ol>
     */
    private void cleanupOrphanedInstanceDirs() {
        if (dbPath == null || dbPath.isEmpty()) {
            return;
        }
        Path root = Path.of(dbPath).toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
            for (Path entry : stream) {
                if (!Files.isDirectory(entry)) {
                    continue;
                }
                Path fileName = entry.getFileName();
                if (fileName == null || !INST_DIR_PATTERN.matcher(fileName.toString()).matches()) {
                    continue;
                }
                Path normalized = entry.toAbsolutePath().normalize();
                if (ACTIVE_INSTANCE_DIRS.contains(normalized)) {
                    continue;
                }
                if (!canSafelyReclaim(normalized)) {
                    continue;
                }
                deleteRecursively(normalized);
            }
        } catch (IOException e) {
            LOG.warn("Failed to scan RocksDB root {} for orphaned inst-N directories", root, e);
        }
    }

    private boolean canSafelyReclaim(Path instDir) {
        Path lockFile = instDir.resolve("LOCK");
        if (!Files.exists(lockFile)) {
            return true;
        }
        try (FileChannel channel = FileChannel.open(lockFile,
                StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            FileLock lock = channel.tryLock();
            if (lock == null) {
                return false;
            }
            lock.release();
            return true;
        } catch (OverlappingFileLockException | IOException e) {
            LOG.debug("Skipping locked or inaccessible RocksDB dir {}", instDir, e);
            return false;
        }
    }

    private void deleteRecursively(Path dir) {
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                    Files.deleteIfExists(d);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            LOG.warn("Failed to delete orphaned RocksDB instance directory {}", dir, e);
        }
    }

    private AtomicInteger backendCounter() {
        if (backendCounter == null) {
            backendCounter = new AtomicInteger();
        }
        return backendCounter;
    }

    private AtomicBoolean startupCleaned() {
        if (startupCleaned == null) {
            startupCleaned = new AtomicBoolean(false);
        }
        return startupCleaned;
    }

    /** Monotonic per-factory backend slot counter (AR-3/REG-9 directory isolation). */
    private transient AtomicInteger backendCounter = new AtomicInteger();

    /** Ensures startup orphan cleanup runs at most once per factory instance. */
    private transient AtomicBoolean startupCleaned = new AtomicBoolean(false);

    /**
     * plan 2511 C5-002 (engine checkpoint-mode coherence): pins the snapshot form
     * of every keyed backend created from this factory. See
     * {@link IStateBackend#setIncrementalCheckpointEnabled(boolean)}.
     */
    @Override
    public void setIncrementalCheckpointEnabled(boolean incrementalCheckpointEnabled) {
        this.incrementalCheckpointEnabled = incrementalCheckpointEnabled;
    }

    @Override
    public IOperatorStateBackend createOperatorStateBackend() {
        return new MemoryOperatorStateBackend();
    }
}
