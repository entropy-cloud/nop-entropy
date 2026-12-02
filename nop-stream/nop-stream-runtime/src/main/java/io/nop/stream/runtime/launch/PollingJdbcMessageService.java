/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://github.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.launch;

import java.io.ByteArrayInputStream;
import java.io.ObjectInputFilter;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.nop.api.core.message.IMessageConsumeContext;
import io.nop.api.core.message.IMessageConsumer;
import io.nop.api.core.message.IMessageService;
import io.nop.api.core.message.IMessageSubscription;
import io.nop.api.core.message.MessageSendOptions;
import io.nop.api.core.message.MessageSubscribeOptions;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dataset.IDataSet;
import io.nop.message.core.channel.ChannelBacklogProbe;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.runtime.ledger.LedgerRetentionConfig;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;

/**
 * Stage 42 Phase 1: minimal cross-JVM {@link IMessageService} backed by a shared
 * JDBC database (H2 {@code AUTO_SERVER=TRUE} for this harness, but any JDBC DB
 * works). This is the **test-infrastructure alternative** the plan explicitly
 * allows ("a simple shared file/socket-backed message service for tests");
 * production deployments use {@code SysDaoMessageService} / Pulsar.
 *
 * <p><strong>Design</strong>:
 * <ul>
 *   <li>{@code send(topic, message)}: Java-serializes the message (every stream
 *       control-plane + data-plane message type is {@link java.io.Serializable} —
 *       {@code ApiRequest} via {@code ApiMessage}, {@code StreamMessageEnvelope}
 *       directly) and INSERTs a row into
 *       {@code nop_stream_msg_queue(topic, payload BLOB, created_at_ms)}.</li>
 *   <li>{@code subscribe(topic, consumer)}: registers a polling loop that wakes
 *       every {@code pollIntervalMs}, {@code SELECT}s rows with
 *       {@code id > lastSeenId AND topic = ?} in order, deserializes each, and
 *       dispatches to the consumer. Each subscription tracks its own
 *       {@code lastSeenId} cursor.</li>
 *   <li>Topics are concrete strings (no wildcards) — consistent with the stream
 *       control RPC ({@code nop-stream.rpc.task.{nodeId}}) and the deterministic
 *       data-plane topic naming ({@code nop-stream.data.{jobId}.{edgeId}.{subtaskIndex}}).</li>
 *   <li>Subscribe-time cursor bootstraps at the current MAX(id) so a new
 *       subscriber does NOT receive backlog published before it subscribed
 *       (matches {@link io.nop.message.core.local.LocalMessageService} semantics).</li>
 * </ul>
 *
 * <p><strong>Limitations</strong> (acceptable for test infrastructure):
 * <ul>
 *   <li>At-least-once delivery within a single subscriber — a crash between
 *       dispatch and cursor advance may redeliver. The stream runtime already
 *       handles redelivery via fencing epochs + exactly-once sink contracts.</li>
 *   <li>W-05 (CRA 8.42 R4-02, ruling C.1): failed DATA-plane rows (payload
 *       deserialization failure / consumer delivery exception) are NEVER silently
 *       skipped with the cursor advanced past them. An aware subscriber
 *       ({@code WireDecodeFailureAware} — via the adapter's delegating
 *       {@code AdaptingConsumer} in the composed chain) receives the typed
 *       channel failure; a non-aware subscriber hits the poison-row fail-loud
 *       wedge (typed throw, cursor NOT advanced, the row retried until the
 *       damaged row is repaired). Control-plane rows keep the legacy
 *       warn+skip+cursor-advance semantics (RPC callers have timeout backstops;
 *       wedging the control channel would pin deploy/cancel/ACK).</li>
 *   <li>Topic-pattern subscriptions are not supported (not needed by the
 *       control RPC or the data plane).</li>
 *   <li>Fan-out: multiple subscribers on the same topic each see all messages
 *       (publish-subscribe semantics, matching {@code LocalMessageService}).</li>
 * </ul>
 */
public class PollingJdbcMessageService implements IMessageService, AutoCloseable, ChannelBacklogProbe,
        io.nop.stream.runtime.transport.CursorStartSubscribe {

    private static final Logger LOG = LoggerFactory.getLogger(PollingJdbcMessageService.class);

    /** 裁定⑥⑨共享参数：单 poll 有界批量（LIMIT），缺省 500，&le;0 装配期 fail-fast。 */
    public static final String POLL_BATCH_SIZE_KEY = "nop.stream.launch.poll-batch-size";
    public static final int DEFAULT_POLL_BATCH_SIZE = 500;
    /**
     * RC-1 (recovery-convergence roadmap): poller pool sizing. The pools are
     * shared by EVERY subscription of their plane (single pool, multiple
     * topics), so a recovery window with several concurrent data topics on one
     * TaskManager competes for the same threads. The default scales with the
     * CPU budget instead of the fixed 2-thread floor; a floor of 2 is kept for
     * 1-2 core environments. Configurable via
     * {@code nop.stream.launch.data-poller-threads} /
     * {@code nop.stream.launch.control-poller-threads} (same fail-fast parse
     * contract as {@link #POLL_BATCH_SIZE_KEY}).
     */
    public static final String DATA_POLLER_THREADS_KEY = "nop.stream.launch.data-poller-threads";
    public static final String CONTROL_POLLER_THREADS_KEY = "nop.stream.launch.control-poller-threads";

    /**
     * W-05 (CRA 8.42 R4-02, ruling C.1): the data-plane topic prefix, shared with
     * adjudication ⑥'s faceting fact ({@code pollExecutorFor} — same prefix, one
     * constant now). Data-plane rows whose delivery fails are escalated to a
     * typed failure (never silently skipped); control-plane rows keep warn+skip.
     */
    static final String DATA_TOPIC_PREFIX = "nop-stream.data.";

    private final IJdbcTemplate jdbcTemplate;
    private final long pollIntervalMs;
    private final int pollBatchSize;
    /** C8-011 裁定⑥：数据面 poll/派发线程池（topic 前缀 {@code nop-stream.data.}）。 */
    private final ScheduledExecutorService dataPoller;
    /** C8-011 裁定⑥：控制面调度线程池（部署/取消/协调指令），与数据面分离。 */
    private final ScheduledExecutorService controlPoller;
    /** C8-003 裁定⑧：msg_queue 形态 A 周期清理调度器（retention-days>0 时创建）。 */
    private volatile ScheduledExecutorService retentionSweeper;
    private volatile java.util.concurrent.ScheduledFuture<?> retentionTask;
    private final AtomicLong retentionCleanupInvocations = new AtomicLong();
    private final LedgerRetentionConfig retentionConfig;
    private final Map<String, List<Subscription>> subscriptions = new ConcurrentHashMap<>();
    private final String queueTable;
    private volatile boolean initialized = false;

    public PollingJdbcMessageService(IJdbcTemplate jdbcTemplate, long pollIntervalMs) {
        this(jdbcTemplate, pollIntervalMs, "nop_stream_msg_queue");
    }

    public PollingJdbcMessageService(IJdbcTemplate jdbcTemplate, long pollIntervalMs, String queueTable) {
        this(jdbcTemplate, pollIntervalMs, queueTable, defaultPollBatchSize(),
                LedgerRetentionConfig.msgqueueFace());
    }

    /**
     * Full constructor. {@code pollBatchSize} is the single-poll LIMIT shared by
     * the faceted poller (裁定⑥) and the bounded read path (裁定⑨); values &le; 0
     * fail fast at assembly time. {@code retentionConfig} carries the R01 SSOT
     * msgqueue face parameters ({@code nop.stream.ledger.msgqueue.*}).
     */
    public PollingJdbcMessageService(IJdbcTemplate jdbcTemplate, long pollIntervalMs, String queueTable,
                                     int pollBatchSize, LedgerRetentionConfig retentionConfig) {
        if (pollBatchSize <= 0) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    POLL_BATCH_SIZE_KEY + " must be > 0 (single-poll batch limit): " + pollBatchSize);
        }
        this.jdbcTemplate = jdbcTemplate;
        this.pollIntervalMs = pollIntervalMs;
        this.pollBatchSize = pollBatchSize;
        this.queueTable = queueTable;
        this.retentionConfig = retentionConfig;
        this.dataPoller = Executors.newScheduledThreadPool(pollerThreads(DATA_POLLER_THREADS_KEY, 2),
                namedFactory("polling-jdbc-msg-data"));
        this.controlPoller = Executors.newScheduledThreadPool(pollerThreads(CONTROL_POLLER_THREADS_KEY, 2),
                namedFactory("polling-jdbc-msg-control"));
    }

    /**
     * RC-1 sizing: explicit config wins (fail-fast parse); otherwise scale with
     * the CPU budget (quarter of the cores, floor {@code floor}) — bounded, never
     * a fixed starvation-prone 2 under a multi-topic recovery window.
     */
    private static int pollerThreads(String key, int floor) {
        String raw = System.getProperty(key);
        if (raw != null && !raw.isBlank()) {
            final int parsed;
            try {
                parsed = Integer.parseInt(raw.trim());
            } catch (NumberFormatException e) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        key + " must be an integer, got: " + raw);
            }
            if (parsed <= 0) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        key + " must be > 0: " + parsed);
            }
            return parsed;
        }
        return Math.max(floor, Runtime.getRuntime().availableProcessors() / 4);
    }

    private static int defaultPollBatchSize() {
        String raw = System.getProperty(POLL_BATCH_SIZE_KEY);
        if (raw == null || raw.isBlank()) {
            return DEFAULT_POLL_BATCH_SIZE;
        }
        // plan 2585 Phase 2：配置解析 fail-fast（类型化 StreamException，非裸 NumberFormatException）
        final int parsed;
        try {
            parsed = Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    POLL_BATCH_SIZE_KEY + " must be an integer, got: " + raw);
        }
        if (parsed <= 0) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    POLL_BATCH_SIZE_KEY + " must be > 0 (single-poll batch limit): " + parsed);
        }
        return parsed;
    }

    private static java.util.concurrent.ThreadFactory namedFactory(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    /** Idempotently creates the queue table. Must be called once before use. */
    public synchronized void initialize() {
        if (initialized) {
            return;
        }
        jdbcTemplate.executeUpdate(SQL.begin()
                .sql("CREATE TABLE IF NOT EXISTS " + queueTable + " ("
                        + " id BIGINT AUTO_INCREMENT"
                        + ", topic VARCHAR(256) NOT NULL"
                        + ", payload BLOB"
                        + ", created_at_ms BIGINT NOT NULL"
                        + ", PRIMARY KEY(id)"
                        + ")")
                .end());
        // CREATE INDEX IF NOT EXISTS is racy across concurrent JVMs sharing the
        // same H2 AUTO_SERVER DB — both see "not exists", both try to create,
        // the loser throws "object already exists". Catch + ignore that specific
        // case so multi-JVM bootstrap is robust.
        try {
            jdbcTemplate.executeUpdate(SQL.begin()
                    .sql("CREATE INDEX IF NOT EXISTS idx_" + queueTable + "_topic_id"
                            + " ON " + queueTable + "(topic, id)")
                    .end());
        } catch (Exception e) {
            if (chainContainsAlreadyExists(e)) {
                LOG.info("Index idx_{}_topic_id already exists (concurrent init); skipping",
                        queueTable);
            } else {
                throw e;
            }
        }
        initialized = true;
        LOG.info("PollingJdbcMessageService initialized (table={}, pollIntervalMs={}, pollBatchSize={})",
                queueTable, pollIntervalMs, pollBatchSize);
        scheduleRetentionCleanup();
    }

    /**
     * C8-003 (plan 2510 裁定⑧, R01 形态 A): schedule the msg_queue retention
     * cleanup on the service's own lifecycle hook ({@link #initialize()} is the
     * production-reachable entry — every send/subscribe path and the launch
     * mains call it). Disabled by {@code nop.stream.ledger.msgqueue.retention-days=0}.
     */
    private void scheduleRetentionCleanup() {
        if (retentionConfig.getRetentionDays() <= 0) {
            LOG.info("msg_queue retention cleanup disabled (retention-days=0, face={})",
                    retentionConfig.getFace());
            return;
        }
        if (retentionTask != null) {
            return;
        }
        synchronized (this) {
            if (retentionTask != null) {
                return;
            }
            ScheduledExecutorService sweeper = Executors.newSingleThreadScheduledExecutor(
                    namedFactory("polling-jdbc-msg-retention"));
            retentionSweeper = sweeper;
            retentionTask = sweeper.scheduleWithFixedDelay(this::runRetentionCleanupGuarded,
                    retentionConfig.getCleanupIntervalMs(), retentionConfig.getCleanupIntervalMs(),
                    TimeUnit.MILLISECONDS);
        }
        LOG.info("msg_queue retention cleanup scheduled (table={}, retentionDays={}, intervalMs={}, deleteBatchSize={})",
                queueTable, retentionConfig.getRetentionDays(), retentionConfig.getCleanupIntervalMs(),
                retentionConfig.getDeleteBatchSize());
    }

    private void runRetentionCleanupGuarded() {
        try {
            int deleted = runRetentionCleanupOnce();
            if (deleted > 0) {
                LOG.info("msg_queue retention cleanup deleted {} dispatched rows (table={})", deleted, queueTable);
            }
        } catch (Exception e) {
            // R01 §3.1 第5项: cleanup failure = explicit ERROR (nop.<module>.ledger.cleanup-fail
            // shape) + visible counter; never an empty catch; single failure must not break the chain.
            // W-13 (CRA 8.41 R4-01, ruling E.1 补遗): the schedule stays armed and the
            // counter stays visible, but the repeating ERROR is suppressed to the
            // three-state window (first full / aggregate / cleared).
            retentionCleanupFailedCount++;
            io.nop.stream.runtime.support.PeriodicFailureSuppressor.Action a =
                    msgqueueCleanupFailureSuppressor.failure(e);
            if (a == io.nop.stream.runtime.support.PeriodicFailureSuppressor.Action.LOG_FULL) {
                LOG.error("nop.stream.ledger.msgqueue cleanup-fail: retention cleanup failed for table {} "
                        + "(failures={}) — schedule stays armed", queueTable, retentionCleanupFailedCount, e);
            } else if (a == io.nop.stream.runtime.support.PeriodicFailureSuppressor.Action.LOG_AGGREGATE) {
                LOG.warn("nop.stream.ledger.msgqueue cleanup-fail: retention cleanup still failing for "
                                + "table {} (failures={}) — {} suppressed in the last {}ms window; last: {}",
                        queueTable, retentionCleanupFailedCount,
                        msgqueueCleanupFailureSuppressor.getLastWindowSuppressedCount(),
                        msgqueueCleanupFailureSuppressor.getWindowMs(),
                        msgqueueCleanupFailureSuppressor.getLastSummary());
            }
            // Action.SUPPRESS: silent — the failure is counted (failures= on the
            // next full/aggregate entry) and the schedule stays armed
        }
    }

    private int retentionCleanupFailedCount = 0;

    // W-13 (CRA 8.41 R4-01, ruling E.1 补遗 — the 8.16 裁定⑧ cleanup chain's
    // repeating failure log): three-state suppression; the counter and the armed
    // schedule stay visible, only the log volume is windowed.
    final io.nop.stream.runtime.support.PeriodicFailureSuppressor msgqueueCleanupFailureSuppressor =
            new io.nop.stream.runtime.support.PeriodicFailureSuppressor(
                    "polling-jdbc.msgqueue-cleanup-fail", 30_000L);

    /**
     * One retention pass (also invoked directly by tests): deletes rows that are
     * BOTH at or behind the per-topic dispatched position AND older than the
     * retention TTL (双谓词取交，裁定⑧). Topics without a dispatched position
     * (no subscription / restarted process before cursor rebuild) are
     * conservatively skipped — retention never deletes undispatched rows.
     *
     * @return the number of rows deleted
     */
    public int runRetentionCleanupOnce() {
        retentionCleanupInvocations.incrementAndGet();
        int retentionDays = retentionConfig.getRetentionDays();
        if (retentionDays <= 0) {
            return 0;
        }
        long cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(retentionDays);
        int batchSize = retentionConfig.getDeleteBatchSize();
        int deleted = 0;
        for (Map.Entry<String, List<Subscription>> entry : subscriptions.entrySet()) {
            String topic = entry.getKey();
            Long position = dispatchedPosition(entry.getValue());
            if (position == null) {
                continue;
            }
            while (true) {
                List<Long> ids = jdbcTemplate.executeQuery(SQL.begin()
                        .sql("SELECT id FROM " + queueTable
                                + " WHERE topic = ? AND id <= ? AND created_at_ms < ? ORDER BY id ASC LIMIT ?",
                                topic, position, cutoff, batchSize)
                        .end(), PollingJdbcMessageService::readIds);
                if (ids.isEmpty()) {
                    break;
                }
                jdbcTemplate.executeUpdate(SQL.begin()
                        .sql("DELETE FROM " + queueTable + " WHERE id IN (" + idList(ids) + ")")
                        .end());
                deleted += ids.size();
                if (ids.size() < batchSize) {
                    break;
                }
            }
        }
        return deleted;
    }

    /**
     * The per-topic dispatched position: the MINIMUM {@code lastSeenId} across
     * the topic's live subscriptions (every subscriber must have consumed past a
     * row before it is deletable). Null = no live subscription — the restart
     * conservative-pause window of 裁定⑧.
     */
    private Long dispatchedPosition(List<Subscription> subs) {
        Long min = null;
        for (Subscription sub : subs) {
            if (sub.isCancelled()) {
                continue;
            }
            long cursor = sub.lastSeenId();
            if (min == null || cursor < min) {
                min = cursor;
            }
        }
        return min;
    }

    private static String idList(List<Long> ids) {
        StringBuilder sb = new StringBuilder();
        for (Long id : ids) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(id);
        }
        return sb.toString();
    }

    private static List<Long> readIds(IDataSet dataSet) {
        List<Long> ids = new ArrayList<>();
        while (dataSet.hasNext()) {
            io.nop.dataset.IDataRow r = dataSet.next();
            ids.add(r.getLong(0));
        }
        return ids;
    }

    /**
     * C8-003 (裁定⑧ b-half): WI6 producer gate capability — the backlog is the
     * number of UNCONSUMED rows for the topic (id &gt; dispatched cursor; no live
     * subscription cursor yet = all rows count as unconsumed, the conservative
     * backpressure direction).
     */
    @Override
    public long backlog(String topic) {
        List<Subscription> subs = subscriptions.get(topic);
        Long position = subs == null ? null : dispatchedPosition(subs);
        long cursor = position == null ? 0L : position;
        return jdbcTemplate.executeQuery(SQL.begin()
                .sql("SELECT COUNT(*) FROM " + queueTable + " WHERE topic = ? AND id > ?", topic, cursor)
                .end(), dataSet -> {
            if (dataSet.hasNext()) {
                return dataSet.next().getLong(0);
            }
            return 0L;
        });
    }

    /** Rule-23 接线证据: the retention schedule is armed on the lifecycle hook. */
    public boolean isRetentionCleanupScheduled() {
        return retentionTask != null && !retentionTask.isCancelled();
    }

    /** Rule-23 接线证据: the scheduled task really invokes the cleanup body. */
    public long retentionCleanupInvocations() {
        return retentionCleanupInvocations.get();
    }

    /** Rule-25 观测面: cleanup failures are counted, never swallowed. */
    public int retentionCleanupFailures() {
        return retentionCleanupFailedCount;
    }

    private static boolean chainContainsAlreadyExists(Throwable t) {
        Throwable cursor = t;
        while (cursor != null) {
            String msg = cursor.getMessage();
            if (msg != null && msg.toLowerCase().contains("already exists")) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    /** Drops all rows for topics starting with {@code prefix}. Test-cleanup helper. */
    public void clearTopics(String prefix) {
        jdbcTemplate.executeUpdate(SQL.begin()
                .sql("DELETE FROM " + queueTable + " WHERE topic LIKE ?", prefix + "%")
                .end());
    }

    @Override
    public IMessageSubscription subscribe(String topic, IMessageConsumer listener, MessageSubscribeOptions options) {
        if (StringHelper.isEmpty(topic)) {
            throw new IllegalArgumentException("topic must not be empty");
        }
        if (listener == null) {
            throw new IllegalArgumentException("listener must not be null");
        }
        if (!initialized) {
            initialize();
        }

        Subscription sub = new Subscription(topic, listener);
        subscriptions.computeIfAbsent(topic, k -> new CopyOnWriteArrayList<>()).add(sub);
        sub.start();
        return sub;
    }

    /**
     * Parallel2Pc recovery protocol (2026-11-29 residual fix): explicit-start
     * subscription face ({@link CursorStartSubscribe}). Identical to
     * {@link #subscribe(String, IMessageConsumer, MessageSubscribeOptions)}
     * except the dispatch cursor bootstraps at {@code startCursor} instead of
     * the topic-start default — the recovery redeploy path uses the
     * checkpointed per-channel consumption cursor so the durable queue replays
     * exactly the post-cut backlog once (from-start re-subscription on every
     * recovery re-delivered the whole pre-kill backlog and re-derived committed
     * outputs at new epochs, the duplicate-commit convergence failure).
     */
    @Override
    public IMessageSubscription subscribeFromCursor(String topic, IMessageConsumer listener, long startCursor) {
        if (StringHelper.isEmpty(topic)) {
            throw new IllegalArgumentException("topic must not be empty");
        }
        if (listener == null) {
            throw new IllegalArgumentException("listener must not be null");
        }
        if (startCursor < 0L) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "subscribeFromCursor startCursor must be >= 0, got: " + startCursor);
        }
        if (!initialized) {
            initialize();
        }
        Subscription sub = new Subscription(topic, listener, startCursor);
        subscriptions.computeIfAbsent(topic, k -> new CopyOnWriteArrayList<>()).add(sub);
        sub.start();
        return sub;
    }


    @Override
    public void send(String topic, Object message, MessageSendOptions options) {
        if (!initialized) {
            initialize();
        }
        byte[] payload = javaSerialize(message);
        jdbcTemplate.executeUpdate(SQL.begin()
                .sql("INSERT INTO " + queueTable
                        + " (topic, payload, created_at_ms) VALUES(?,?,?)", topic, payload, System.currentTimeMillis())
                .end());
    }

    @Override
    public java.util.concurrent.CompletionStage<Void> sendAsync(String topic, Object message, MessageSendOptions options) {
        send(topic, message, options);
        return java.util.concurrent.CompletableFuture.completedFuture(null);
    }

    @Override
    public void close() {
        shutdownExecutor(dataPoller, "data poller");
        shutdownExecutor(controlPoller, "control poller");
        ScheduledExecutorService sweeper = retentionSweeper;
        if (sweeper != null) {
            shutdownExecutor(sweeper, "retention sweeper");
        }
        subscriptions.clear();
    }

    private static void shutdownExecutor(ScheduledExecutorService executor, String name) {
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                LOG.warn("PollingJdbcMessageService {} did not terminate cleanly", name);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * S6 test seam (CRA 8.42 R4-02 red pin E2-W-05): the live subscriptions of one
     * topic, so the focused pin can read the persisted cursor position. Read-only.
     */
    java.util.List<Subscription> subscriptionsForTest(String topic) {
        List<Subscription> subs = subscriptions.get(topic);
        return subs == null ? java.util.List.of() : subs;
    }

    /**
     * Returns the total count of queued rows for diagnostics and tests.
     */
    public int countRows(String topicPrefix) {
        return jdbcTemplate.executeQuery(SQL.begin()
                .sql("SELECT COUNT(*) FROM " + queueTable + " WHERE topic LIKE ?", topicPrefix + "%")
                .end(), dataSet -> {
            if (dataSet.hasNext()) {
                return dataSet.next().getInt(0);
            }
            return 0;
        });
    }

    private static byte[] javaSerialize(Object message) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(message);
            return baos.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(
                    "PollingJdbcMessageService failed to Java-serialize message for topic "
                            + "(type=" + (message == null ? "null" : message.getClass().getName()) + "): " + e,
                    e);
        }
    }

    /**
     * AR-5(a1) fix (2026-12-01 audit, adjudicated P0): the shared
     * {@code nop_stream_msg_queue} table is a trust boundary — any writer to it
     * can inject a Java-serialized payload, so bare
     * {@link ObjectInputStream#readObject()} was a deserialization-RCE face on
     * the JobCoordinator/TaskManager pollers. The stream is now guarded by a
     * strict JEP 290 filter: platform + message-envelope classes and the JDK
     * basics the envelopes carry are ALLOWED, everything else is REJECTED, with
     * depth/reference/byte limits against deserialization bombs. Payloads with
     * custom classes can be admitted via
     * {@code nop.stream.msgqueue.deser.extra-allowed-prefixes} (comma-separated,
     * same escape-hatch contract as StreamDeserializationFilter).
     */
    private static Object javaDeserialize(byte[] bytes) {
        try (ByteArrayInputStream bais = new ByteArrayInputStream(bytes);
             ObjectInputStream ois = new ObjectInputStream(bais) {
                 @Override
                 protected Class<?> resolveClass(java.io.ObjectStreamClass desc)
                         throws java.io.IOException, ClassNotFoundException {
                     try {
                         rejectIfNotAllowed(desc.getName());
                     } catch (java.io.InvalidClassException e) {
                         throw e;
                     }
                     return super.resolveClass(desc);
                 }

                 // DESER-FILTER-C (plan 2026-12-02 Phase 4): the default
                 // resolveProxyClass does NOT route through resolveClass, so a
                 // dynamic-proxy descriptor previously bypassed the allow-list
                 // (the classic gadget entry). Every proxy interface now goes
                 // through the same verdict as ordinary classes.
                 @Override
                 protected Class<?> resolveProxyClass(String[] interfaces)
                         throws java.io.IOException, ClassNotFoundException {
                     for (String iface : interfaces) {
                         try {
                             rejectIfNotAllowed(iface);
                         } catch (java.io.InvalidClassException e) {
                             throw e;
                         }
                     }
                     return super.resolveProxyClass(interfaces);
                 }
             }) {
            ois.setObjectInputFilter(queueDeserLimits());
            return ois.readObject();
        } catch (Exception e) {
            throw new IllegalStateException(
                    "PollingJdbcMessageService failed to Java-deserialize message: " + e, e);
        }
    }

    /**
     * Baseline allow-list: platform beans/envelopes + JDK basics (AR-5a1).
     *
     * <p>DESER-FILTER-C residual-surface declaration: the {@code io.nop.} prefix
     * is deliberately kept as a WHOLE-prefix allowance. Message envelopes carry
     * platform bean types from many {@code io.nop.*} modules; enumerating the
     * exact closure of serializable envelope classes is brittle against
     * refactoring and would break message round-trips on platform upgrades.
     * The residual face — every {@code Serializable} {@code io.nop.*} class
     * becomes an attacker-explorable gadget candidate — is accepted here and
     * compensated by the proxy-interface gate, the array component verdict and
     * the {@code java.lang.reflect.*} hard deny below; the same trade-off is
     * documented on {@code StreamDeserializationFilter} (AR-5a2).
     */
    private static final List<String> DESER_ALLOWED_PREFIXES = List.of(
            "io.nop.",
            "java.lang.",
            "java.util.",
            "java.time.",
            "java.math.",
            "java.io.",
            "java.sql.Timestamp",
            "java.sql.Date"
    );

    /** Extra prefixes escape hatch (same contract as StreamDeserializationFilter). */
    static final String EXTRA_ALLOWED_PREFIXES_PROPERTY =
            "nop.stream.msgqueue.deser.extra-allowed-prefixes";

    private static void rejectIfNotAllowed(String className) throws java.io.InvalidClassException {
        if (className.startsWith("[")) {
            // DESER-FILTER-C: array descriptors are verdicted by their COMPONENT
            // type (the blanket early-return previously admitted any
            // [Lcom.evil.X; descriptor at this layer).
            String component = arrayComponentName(className);
            if (component == null) {
                // primitive array ([I, [J, ...) — no class gadget
                return;
            }
            rejectIfNotAllowed(component);
            return;
        }
        String extra = System.getProperty(EXTRA_ALLOWED_PREFIXES_PROPERTY, "");
        if (!extra.isEmpty()) {
            for (String p : extra.split(",")) {
                String prefix = p.trim();
                if (!prefix.isEmpty() && className.startsWith(prefix)) {
                    return;
                }
            }
        }
        // Explicit deny: dynamic-proxy resolution is the classic gadget entry —
        // never legitimate in a message envelope.
        if (className.startsWith("java.lang.reflect.")) {
            throw new java.io.InvalidClassException(className,
                    "java.lang.reflect.* is never allowed on the message queue (AR-5a1)");
        }
        for (String prefix : DESER_ALLOWED_PREFIXES) {
            if (className.startsWith(prefix)) {
                return;
            }
        }
        throw new java.io.InvalidClassException(className,
                "class not on the message-queue deserialization allow-list (AR-5a1; "
                        + "extend via " + EXTRA_ALLOWED_PREFIXES_PROPERTY + " if legitimate)");
    }

    /**
     * Resource caps + class verdict against deserialization bombs (AR-5a1).
     *
     * <p>DESER-FILTER-C (plan 2026-12-02 Phase 4): the previous pattern filter
     * ended in a bare {@code *}, i.e. ALLOWED-DEFAULT — every class the
     * {@code resolveClass} gate did not name (notably dynamic proxies, whose
     * resolution does not route through {@code resolveClass}) sailed through
     * the JEP 290 layer. The filter is now a programmatic DENIED-DEFAULT
     * verdict: resource caps first, then the SAME allow-list semantics as
     * {@link #rejectIfNotAllowed} (arrays by component type,
     * {@code java.lang.reflect.*} hard-denied — which also covers
     * {@code java.lang.reflect.Proxy}, the class the filter sees for dynamic
     * proxies).
     */
    private static ObjectInputFilter queueDeserLimits() {
        return filterInfo -> {
            if (filterInfo.depth() > QUEUE_MAX_DEPTH) {
                return ObjectInputFilter.Status.REJECTED;
            }
            if (filterInfo.references() > QUEUE_MAX_REFERENCES) {
                return ObjectInputFilter.Status.REJECTED;
            }
            if (filterInfo.streamBytes() > QUEUE_MAX_STREAM_BYTES) {
                return ObjectInputFilter.Status.REJECTED;
            }
            Class<?> clazz = filterInfo.serialClass();
            if (clazz == null) {
                // array descriptors without a resolved component class yet:
                // the component is verdicted when resolved
                return ObjectInputFilter.Status.UNDECIDED;
            }
            return queueClassAllowed(clazz.getName())
                    ? ObjectInputFilter.Status.ALLOWED
                    : ObjectInputFilter.Status.REJECTED;
        };
    }

    // DESER-FILTER-C: resource caps against deserialization bombs (AR-5a1 values kept).
    static final int QUEUE_MAX_DEPTH = 64;
    static final int QUEUE_MAX_REFERENCES = 4096;
    static final long QUEUE_MAX_STREAM_BYTES = 8L * 1024 * 1024;

    /** Shared verdict for the JEP 290 layer and the {@code resolve*Class} gates. */
    static boolean queueClassAllowed(String className) {
        try {
            rejectIfNotAllowed(className);
            return true;
        } catch (java.io.InvalidClassException e) {
            return false;
        }
    }

    /**
     * DESER-FILTER-C: extracts the element class name from an array descriptor
     * ({@code [Ljava.lang.String;} → {@code java.lang.String}); returns null
     * for primitive-array descriptors.
     */
    static String arrayComponentName(String descriptor) {
        int i = 0;
        while (i < descriptor.length() && descriptor.charAt(i) == '[') {
            i++;
        }
        String rest = descriptor.substring(i);
        if (rest.startsWith("L") && rest.endsWith(";")) {
            return rest.substring(1, rest.length() - 1);
        }
        return null;
    }

    /**
     * One subscription tracked by the polling loop. Each subscription has its
     * own {@code lastSeenId} cursor (per-topic publish-subscribe semantics —
     * multiple subscribers on the same topic each see all messages).
     */
    public final class Subscription implements IMessageSubscription {
        private final String topic;
        private final IMessageConsumer consumer;
        /** Parallel2Pc recovery protocol: pinned start cursor; MIN_VALUE = legacy bootstrap. */
        private final long explicitStartCursor;
        private final AtomicLong lastSeenId = new AtomicLong(0L);
        // W-13 (CRA 8.41 R4-01, ruling E.1): per-subscription three-state failure
        // suppression — a 50ms poll cadence failing continuously would otherwise
        // emit ~1.4M ERROR lines/hour. First failure logs full; same-window
        // failures are silent but counted; the window boundary emits ONE aggregate.
        private final io.nop.stream.runtime.support.PeriodicFailureSuppressor pollFailureSuppressor;
        private final io.nop.stream.runtime.support.PeriodicFailureSuppressor consumeFailureSuppressor;
        private volatile boolean cancelled = false;
        private volatile boolean suspended = false;
        private volatile ScheduledFuture<?> task;

        Subscription(String topic, IMessageConsumer consumer) {
            this(topic, consumer, Long.MIN_VALUE);
        }

        /**
         * Parallel2Pc recovery protocol: explicit initial cursor form (see
         * {@link #subscribeFromCursor}). {@code explicitStartCursor ==
         * Long.MIN_VALUE} keeps the legacy topic-start/MAX(id) bootstrap
         * decision in {@code start()}; any other value pins the start cursor
         * exactly (exclusive lower bound), skipping the legacy decision.
         */
        Subscription(String topic, IMessageConsumer consumer, long explicitStartCursor) {
            this.topic = topic;
            this.explicitStartCursor = explicitStartCursor;
            // W-13 (CRA 8.41 R4-01, ruling E.1): initialized here — topic is a
            // blank final assigned by this constructor, not at declaration.
            this.pollFailureSuppressor = new io.nop.stream.runtime.support.PeriodicFailureSuppressor(
                    "polling-jdbc.poll-failed:" + topic, 30_000L);
            this.consumeFailureSuppressor = new io.nop.stream.runtime.support.PeriodicFailureSuppressor(
                    "polling-jdbc.consume-failed:" + topic, 30_000L);
            this.consumer = consumer;
        }

        void start() {
            // Item 14 (composite-scenario distributed): DATA-PLANE topics AND
            // per-node TASK control topics deliver from the topic START (cursor 0),
            // not from the current MAX(id):
            //  - Data-plane topics are deterministic per (jobId, edgeId, src, tgt)
            //    and per-run (the harness drops the queue on startup) — rows before
            //    a subscriber's registration are in-flight records of the CURRENT
            //    run. With the MAX(id) bootstrap, a source that starts emitting
            //    before a slower-deployed downstream consumer subscribed silently
            //    lost those records (exactly-once violation).
            //  - Task control topics carry the node's deployment history
            //    (updateFencingToken pushes strictly precede their matching
            //    deployTask rows, and both replay in id order). A REPLACEMENT
            //    TaskManager bootstrapping at MAX(id) never sees the deploy rows
            //    posted while its predecessor was dead / it was booting — its
            //    subtasks stall until the 60s liveness detector forces another
            //    recovery cascade. Replaying from the start converges the node to
            //    the latest assignment (each epoch push precedes its deploys).
            // The COORDINATOR uplink topic keeps the MAX(id) no-backlog bootstrap:
            //    replaying stale task status reports into a fresh coordinator is
            //    pure noise.
            long initialCursor = 0L;
            if (explicitStartCursor != Long.MIN_VALUE) {
                // Parallel2Pc recovery protocol: the caller pinned the start
                // cursor (checkpointed consumption cut) — skip the legacy
                // bootstrap decision entirely.
                initialCursor = explicitStartCursor;
            } else if (isNoBacklogTopic(topic)) {
                Long maxId = jdbcTemplate.executeQuery(SQL.begin()
                        .sql("SELECT MAX(id) FROM " + queueTable + " WHERE topic = ?", topic)
                        .end(), PollingJdbcMessageService::firstLongOrNull);
                initialCursor = maxId == null ? 0L : maxId;
            }
            lastSeenId.set(initialCursor);
            LOG.info("Subscription started for topic={} at cursor={}", topic, lastSeenId.get());

            this.task = pollExecutorFor(topic).scheduleWithFixedDelay(this::poll,
                    pollIntervalMs, pollIntervalMs, TimeUnit.MILLISECONDS);
        }

        /**
         * C8-011 (plan 2510 裁定⑥): data-plane topics ({@code nop-stream.data.})
         * poll/dispatch on the dedicated data-plane pool; every other topic
         * (deploy/cancel/coordination RPC/control topics) runs on the separate
         * control-plane pool — slow data-plane consumption can no longer starve
         * the control plane.
         */
        private ScheduledExecutorService pollExecutorFor(String topicName) {
            return isDataPlaneTopic(topicName) ? dataPoller : controlPoller;
        }

        /**
         * Item 14: only the coordinator uplink topic keeps the no-backlog bootstrap;
         * every other {@code nop-stream.*} topic is a data-plane channel or a task
         * deployment history of the current run (see {@link #start()}).
         */
        private static boolean isNoBacklogTopic(String topic) {
            return topic.startsWith("nop-stream.rpc.coordinator.");
        }

        /**
         * W-05 (ruling C.1): the data-plane/control-plane boundary, isomorphic with
         * adjudication ⑥'s faceting — data-plane rows escalate failed delivery to
         * a typed failure; control-plane rows keep warn+skip+cursor-advance.
         */
        private static boolean isDataPlaneTopic(String topic) {
            return topic.startsWith(DATA_TOPIC_PREFIX);
        }

        void poll() {
            if (cancelled || suspended) {
                return;
            }
            try {
                long cursor = lastSeenId.get();
                ConsumeContext ctx = new ConsumeContext(topic);
                // C5-010 (plan 2510 裁定⑨): bounded pick - a single poll query
                // materializes at most pollBatchSize rows (LIMIT shared with 裁定⑥);
                // a larger backlog drains across successive poll cycles via the
                // persisted cursor (分批推进至清空, C10-006).
                List<Row> rows = jdbcTemplate.executeQuery(SQL.begin()
                        .sql("SELECT id, payload FROM " + queueTable
                                + " WHERE topic = ? AND id > ? ORDER BY id ASC LIMIT ?", topic, cursor, pollBatchSize)
                        .end(), PollingJdbcMessageService::readRows);
                for (Row row : rows) {
                    Object message;
                    try {
                        message = javaDeserialize(row.payload);
                    } catch (Exception e) {
                        // W-05 (CRA 8.42 R4-02, ruling C.1, face 1): a DATA-plane row
                        // whose payload cannot be deserialized is escalated to a typed
                        // channel failure — a data-plane consumer must never silently
                        // lose a record (the pre-fix warn+skip+cursor-advance created a
                        // permanent invisible gap: cursor already past the row, no
                        // replay entry). Aware consumers receive the same channel
                        // failure the wire-decode path uses; non-aware consumers get
                        // the poison-row fail-loud wedge (typed throw BEFORE the cursor
                        // advances — the outer site-① catch records it, the row is
                        // retried next round). Control-plane rows keep warn+skip: RPC
                        // callers have timeout backstops and wedging the node control
                        // channel would pin deploy/cancel/ACK.
                        LOG.warn("Failed to deserialize payload for topic={} id={}: {}", topic, row.id, e.toString());
                        if (isDataPlaneTopic(topic)) {
                            if (consumer instanceof io.nop.stream.runtime.transport.WireDecodeFailureAware) {
                                ((io.nop.stream.runtime.transport.WireDecodeFailureAware) consumer)
                                        .onWireDecodeFailure(topic, row.payload, e);
                            } else {
                                throw new StreamException(
                                        io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_DATA_PLANE_RECORD_FAILED, e)
                                        .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME, topic)
                                        .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                                                "row id=" + row.id + " failed payload deserialization");
                            }
                        }
                        lastSeenId.set(row.id);
                        continue;
                    }
                    try {
                        if (consumer instanceof io.nop.stream.runtime.transport.DispatchIdAwareMessageConsumer) {
                            ((io.nop.stream.runtime.transport.DispatchIdAwareMessageConsumer) consumer)
                                    .onDispatch(topic, message, ctx, row.id);
                        }
                        consumer.onMessage(topic, message, ctx);
                    } catch (Exception e) {
                        // W-13 site ⑤: three-state suppression (first full, window
                        // aggregate, recovery cleared via the success signal below)
                        io.nop.stream.runtime.support.PeriodicFailureSuppressor.Action a =
                                consumeFailureSuppressor.failure(e);
                        if (a == io.nop.stream.runtime.support.PeriodicFailureSuppressor.Action.LOG_FULL) {
                            LOG.error("Consumer onMessage failed for topic={} id={}", topic, row.id, e);
                        } else if (a == io.nop.stream.runtime.support.PeriodicFailureSuppressor.Action.LOG_AGGREGATE) {
                            LOG.warn("Consumer onMessage failures for topic={} — {} suppressed in the "
                                            + "last {}ms window; last: {}",
                                    topic, consumeFailureSuppressor.getLastWindowSuppressedCount(),
                                    consumeFailureSuppressor.getWindowMs(),
                                    consumeFailureSuppressor.getLastSummary());
                        }
                        // W-05 (ruling C.1, face 2): same escalation shape as the
                        // deserialize face — the suppression caps the LOG VOLUME only
                        // (8.41 ruling E.1 boundary), the failed delivery itself is
                        // still escalated typed. The cursor statement below is
                        // unchanged for the aware face (terminal channel); the
                        // non-aware wedge throw skips it (fail-loud, retried next
                        // round).
                        if (isDataPlaneTopic(topic)) {
                            if (consumer instanceof io.nop.stream.runtime.transport.WireDecodeFailureAware) {
                                ((io.nop.stream.runtime.transport.WireDecodeFailureAware) consumer)
                                        .onWireDecodeFailure(topic, message, e);
                            } else {
                                throw new StreamException(
                                        io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_DATA_PLANE_RECORD_FAILED, e)
                                        .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME, topic)
                                        .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                                                "row id=" + row.id + " failed consumer delivery");
                            }
                        }
                    }
                    lastSeenId.set(row.id);
                }
                // W-13 site ⑤ recovery: a fully-successful poll cycle clears the
                // consumer-failure state (one CLEARED entry on the transition)
                if (consumeFailureSuppressor.success()
                        == io.nop.stream.runtime.support.PeriodicFailureSuppressor.Action.LOG_CLEARED) {
                    LOG.info("Consumer onMessage recovered for topic={} (failure window cleared)", topic);
                }
                // W-13 site ① recovery: the poll cycle itself succeeded
                if (pollFailureSuppressor.success()
                        == io.nop.stream.runtime.support.PeriodicFailureSuppressor.Action.LOG_CLEARED) {
                    LOG.info("Poll recovered for topic={} (failure window cleared)", topic);
                }
            } catch (Exception e) {
                // W-13 site ①: three-state suppression on the 50ms poll cadence
                io.nop.stream.runtime.support.PeriodicFailureSuppressor.Action a =
                        pollFailureSuppressor.failure(e);
                if (a == io.nop.stream.runtime.support.PeriodicFailureSuppressor.Action.LOG_FULL) {
                    LOG.error("Poll failed for topic={}", topic, e);
                } else if (a == io.nop.stream.runtime.support.PeriodicFailureSuppressor.Action.LOG_AGGREGATE) {
                    LOG.warn("Poll failures for topic={} — {} suppressed in the last {}ms window; last: {}",
                            topic, pollFailureSuppressor.getLastWindowSuppressedCount(),
                            pollFailureSuppressor.getWindowMs(), pollFailureSuppressor.getLastSummary());
                }
            }
        }

        long lastSeenId() {
            return lastSeenId.get();
        }

        @Override
        public void cancel() {
            cancelled = true;
            if (task != null) {
                task.cancel(false);
            }
            List<Subscription> subs = subscriptions.get(topic);
            if (subs != null) {
                subs.remove(this);
            }
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public boolean isSuspended() {
            return suspended;
        }

        @Override
        public void suspend() {
            suspended = true;
        }

        @Override
        public void resume() {
            suspended = false;
        }
    }

    private static final class Row {
        final long id;
        final byte[] payload;

        Row(long id, byte[] payload) {
            this.id = id;
            this.payload = payload;
        }
    }

    private static List<Row> readRows(IDataSet dataSet) {
        List<Row> rows = new ArrayList<>();
        while (dataSet.hasNext()) {
            io.nop.dataset.IDataRow r = dataSet.next();
            rows.add(new Row(r.getLong(0), r.getBytes(1)));
        }
        return rows;
    }

    private static Long firstLongOrNull(IDataSet dataSet) {
        if (!dataSet.hasNext()) {
            return null;
        }
        io.nop.dataset.IDataRow r = dataSet.next();
        if (r.isNull(0)) {
            return null;
        }
        return r.getLong(0);
    }

    private static final class ConsumeContext implements IMessageConsumeContext {
        private final String topic;

        ConsumeContext(String topic) {
            this.topic = topic;
        }

        @Override
        public java.util.concurrent.CompletionStage<Void> sendAsync(String topic, Object message, MessageSendOptions options) {
            // The control RPC layer routes replies over its own topics via the
            // enclosing IMessageService; this per-message context is unused.
            throw new UnsupportedOperationException(
                    "ConsumeContext.sendAsync is not supported by PollingJdbcMessageService");
        }
    }
}
