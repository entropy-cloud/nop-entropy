/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.cluster;

import io.nop.api.core.time.CoreMetrics;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.nop.api.core.annotations.core.Internal;
import io.nop.api.core.annotations.txn.TransactionPropagation;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dataset.IDataRow;
import io.nop.dataset.IDataSet;

@Internal
public class JdbcClusterRegistry implements ClusterRegistry {

    private static final Logger LOG = LoggerFactory.getLogger(JdbcClusterRegistry.class);

    private static final String COORDINATOR_TABLE = "nop_stream_coordinator";
    private static final String NODE_TABLE = "nop_stream_node";
    private static final String TASK_ASSIGNMENT_TABLE = "nop_stream_task_assignment";

    private static final String DEFAULT_QUERY_SPACE = "default";

    /**
     * RL-1 (R16-AR-9): default node lease duration applied on registerNode (INSERT and UPDATE
     * branches). Must equal the InMemory default ({@link InMemoryClusterRegistry#LEASE_TIMEOUT_MS})
     * and {@link io.nop.stream.runtime.taskmanager.TaskManager#DEFAULT_LEASE_TIMEOUT_MS} so both
     * implementations share the same semantics (invariant #5).
     */
    static final long DEFAULT_LEASE_TIMEOUT_MS = 15000L;

    private final IJdbcTemplate jdbcTemplate;
    private final String querySpace;

    private volatile boolean tablesInitialized;

    public JdbcClusterRegistry(IJdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, DEFAULT_QUERY_SPACE);
    }

    public JdbcClusterRegistry(IJdbcTemplate jdbcTemplate, String querySpace) {
        this.jdbcTemplate = jdbcTemplate;
        this.querySpace = querySpace != null ? querySpace : DEFAULT_QUERY_SPACE;
    }

    @Override
    public void registerCoordinator(String jobId, String coordinatorId, long fencingEpoch) {
        ensureTables();

        long now = CoreMetrics.currentTimeMillis();

        // Stage 39 (Decision 2, Option B): the runtime fencing representation is a
        // monotonic long, but the persistence column stays VARCHAR(255) (no DDL
        // migration). The boundary conversion is internal to this JDBC impl: the
        // persisted value is String.valueOf(long) — a single numeric value, never
        // the historical composite "leaderId@epoch#recoveryGen".
        String fencingTokenValue = String.valueOf(fencingEpoch);

        // Delete existing coordinator for this job first (upsert pattern)
        SQL deleteSql = SQL.begin().name("deleteCoordinator").querySpace(querySpace)
                .sql("DELETE FROM " + COORDINATOR_TABLE + " WHERE job_id = ?", jobId)
                .end();

        SQL insertSql = SQL.begin().name("insertCoordinator").querySpace(querySpace)
                .sql("INSERT INTO " + COORDINATOR_TABLE +
                                " (job_id, coordinator_id, fencing_token, registered_at) VALUES (?,?,?,?)",
                        jobId, coordinatorId, fencingTokenValue, now)
                .end();

        jdbcTemplate.txn().runInTransaction(querySpace, TransactionPropagation.REQUIRED, txn -> {
            jdbcTemplate.executeUpdate(deleteSql);
            jdbcTemplate.executeUpdate(insertSql);
            return null;
        });

        LOG.debug("Registered coordinator {} for job {} with fencing epoch {}", coordinatorId, jobId, fencingEpoch);
    }

    @Override
    public CoordinatorInfo getActiveCoordinator(String jobId) {
        if (!coordinatorTableExists()) {
            return null;
        }

        SQL sql = SQL.begin().name("getActiveCoordinator").querySpace(querySpace)
                .sql("SELECT job_id, coordinator_id, fencing_token, registered_at FROM " + COORDINATOR_TABLE +
                        " WHERE job_id = ?", jobId)
                .end();

        return queryFirst(sql, this::mapCoordinatorInfo);
    }

    @Override
    public void registerNode(String nodeId, String endpoint, int capacity) {
        registerNode(nodeId, endpoint, capacity, "");
    }

    @Override
    public void registerNode(String nodeId, String endpoint, int capacity, String instanceId) {
        ensureTables();

        long now = CoreMetrics.currentTimeMillis();
        // RL-1 (R16-AR-9): a freshly registered node must be immediately visible to the scheduler,
        // so both the INSERT and the UPDATE branch persist a valid lease expiry (now + default
        // timeout) instead of 0L / a stale value. Otherwise the node is invisible until the first
        // renewLease (INSERT wrote 0L) or forever if the persisted lease already expired (UPDATE
        // path after a node restart, see TestClusterRegistryConsistencyInvariant).
        long leaseExpireAt = now + DEFAULT_LEASE_TIMEOUT_MS;

        SQL existsSql = SQL.begin().name("nodeExists").querySpace(querySpace)
                .sql("SELECT 1 FROM " + NODE_TABLE + " WHERE node_id = ?", nodeId)
                .end();

        SQL updateSql = SQL.begin().name("updateNode").querySpace(querySpace)
                .sql("UPDATE " + NODE_TABLE +
                                " SET endpoint = ?, capacity = ?, last_heartbeat_at = ?, lease_expire_at = ?, instance_id = ? WHERE node_id = ?",
                        endpoint, capacity, now, leaseExpireAt, instanceId, nodeId)
                .end();

        SQL insertSql = SQL.begin().name("insertNode").querySpace(querySpace)
                .sql("INSERT INTO " + NODE_TABLE +
                                " (node_id, endpoint, capacity, registered_at, last_heartbeat_at, lease_expire_at, instance_id) VALUES (?,?,?,?,?,?,?)",
                        nodeId, endpoint, capacity, now, now, leaseExpireAt, instanceId)
                .end();

        jdbcTemplate.txn().runInTransaction(querySpace, TransactionPropagation.REQUIRED, txn -> {
            boolean exists = jdbcTemplate.exists(existsSql);
            if (exists) {
                jdbcTemplate.executeUpdate(updateSql);
            } else {
                jdbcTemplate.executeUpdate(insertSql);
            }
            return null;
        });

        LOG.debug("Registered node {} at endpoint {} with capacity {}", nodeId, endpoint, capacity);
    }

    @Override
    public boolean renewLease(String nodeId, long leaseTimeoutMs) {
        return renewLease(nodeId, leaseTimeoutMs, "");
    }

    @Override
    public boolean renewLease(String nodeId, long leaseTimeoutMs, String instanceId) {
        if (!nodeTableExists()) {
            return false;
        }

        long now = CoreMetrics.currentTimeMillis();
        long expireAt = now + leaseTimeoutMs;

        SQL sql = SQL.begin().name("renewLease").querySpace(querySpace)
                .sql("UPDATE " + NODE_TABLE +
                                " SET last_heartbeat_at = ?, lease_expire_at = ?, instance_id = ? WHERE node_id = ?",
                        now, expireAt, instanceId, nodeId)
                .end();

        long rows = jdbcTemplate.executeUpdate(sql);
        return rows > 0;
    }

    @Override
    public LeaseInfo getNodeLease(String nodeId) {
        if (!nodeTableExists()) {
            return null;
        }

        SQL sql = SQL.begin().name("getNodeLease").querySpace(querySpace)
                .sql("SELECT node_id, last_heartbeat_at, lease_expire_at FROM " + NODE_TABLE +
                        " WHERE node_id = ?", nodeId)
                .end();

        return queryFirst(sql, this::mapLeaseInfo);
    }

    @Override
    public List<NodeInfo> getActiveNodes() {
        if (!nodeTableExists()) {
            return new ArrayList<>();
        }

        long now = CoreMetrics.currentTimeMillis();

        SQL sql = SQL.begin().name("getActiveNodes").querySpace(querySpace)
                .sql("SELECT node_id, endpoint, capacity, registered_at, last_heartbeat_at, instance_id FROM " + NODE_TABLE +
                        " WHERE lease_expire_at > ?", now)
                .end();

        List<NodeInfo> result = new ArrayList<>();
        jdbcTemplate.executeQuery(sql, dataSet -> {
            for (IDataRow row : dataSet) {
                result.add(mapNodeInfoFromRow(row));
            }
            return null;
        });
        return result;
    }

    @Override
    public void assignTask(String jobId, String vertexId, int subtaskIndex,
                           String nodeId, String attemptId, long fencingEpoch,
                           int attemptNumber) {
        ensureTables();

        long now = CoreMetrics.currentTimeMillis();

        // Stage 39 (Decision 2, Option B): persist the long fencing epoch as a
        // single numeric VARCHAR value (no composite String, no DDL migration).
        String fencingTokenValue = String.valueOf(fencingEpoch);

        // G56: preserve attempt history. Do NOT delete prior rows for the same
        // (jobId, vertexId, subtaskIndex) — INSERT a new row with an incremented
        // attempt_number. The PRIMARY KEY now includes attempt_number so the same
        // task can carry multiple attempt rows. (#24 — no silent skip: a duplicate
        // INSERT will throw a constraint violation that surfaces the caller bug.)
        SQL insertSql = SQL.begin().name("insertTaskAssignment").querySpace(querySpace)
                .sql("INSERT INTO " + TASK_ASSIGNMENT_TABLE +
                                " (job_id, vertex_id, subtask_index, node_id, attempt_id, fencing_token, assigned_at, attempt_number)" +
                                " VALUES (?,?,?,?,?,?,?,?)",
                        jobId, vertexId, subtaskIndex, nodeId, attemptId, fencingTokenValue, now, attemptNumber)
                .end();

        jdbcTemplate.executeUpdate(insertSql);

        LOG.debug("Assigned task {}/{}/{} to node {} with attempt {} (attemptNumber={})",
                jobId, vertexId, subtaskIndex, nodeId, attemptId, attemptNumber);
    }

    @Override
    public TaskAssignment getTaskAssignment(String jobId, String vertexId, int subtaskIndex) {
        if (!taskAssignmentTableExists()) {
            return null;
        }

        // Latest attempt = MAX(attempt_number) for the same (job, vertex, subtask)
        SQL sql = SQL.begin().name("getTaskAssignment").querySpace(querySpace)
                .sql("SELECT job_id, vertex_id, subtask_index, node_id, attempt_id, fencing_token, assigned_at, attempt_number" +
                        " FROM " + TASK_ASSIGNMENT_TABLE +
                        " WHERE job_id = ? AND vertex_id = ? AND subtask_index = ?" +
                        " ORDER BY attempt_number DESC LIMIT 1",
                        jobId, vertexId, subtaskIndex)
                .end();

        return queryFirst(sql, this::mapTaskAssignment);
    }

    @Override
    public List<TaskAssignment> getAttemptHistory(String jobId, String vertexId, int subtaskIndex) {
        List<TaskAssignment> result = new ArrayList<>();
        if (!taskAssignmentTableExists()) {
            return result;
        }

        SQL sql = SQL.begin().name("getAttemptHistory").querySpace(querySpace)
                .sql("SELECT job_id, vertex_id, subtask_index, node_id, attempt_id, fencing_token, assigned_at, attempt_number" +
                        " FROM " + TASK_ASSIGNMENT_TABLE +
                        " WHERE job_id = ? AND vertex_id = ? AND subtask_index = ?" +
                        " ORDER BY attempt_number ASC",
                        jobId, vertexId, subtaskIndex)
                .end();

        jdbcTemplate.executeQuery(sql, dataSet -> {
            for (IDataRow row : dataSet) {
                result.add(mapTaskAssignmentRow(row));
            }
            return null;
        });
        return result;
    }

    @Override
    public void removeTaskAssignment(String jobId, String vertexId, int subtaskIndex) {
        if (!taskAssignmentTableExists()) {
            return;
        }

        // G56: remove ALL attempt rows for this task (used by globalRecovery clear)
        SQL sql = SQL.begin().name("removeTaskAssignment").querySpace(querySpace)
                .sql("DELETE FROM " + TASK_ASSIGNMENT_TABLE +
                                " WHERE job_id = ? AND vertex_id = ? AND subtask_index = ?",
                        jobId, vertexId, subtaskIndex)
                .end();

        jdbcTemplate.executeUpdate(sql);
    }

    @Override
    public void removeJobTaskAssignments(String jobId) {
        if (!taskAssignmentTableExists()) {
            return;
        }

        // C1-006: terminal-job cleanup by job_id predicate (same statement shape
        // as removeTaskAssignment, scoped to the whole job).
        SQL sql = SQL.begin().name("removeJobTaskAssignments").querySpace(querySpace)
                .sql("DELETE FROM " + TASK_ASSIGNMENT_TABLE + " WHERE job_id = ?", jobId)
                .end();
        long deleted = jdbcTemplate.executeUpdate(sql);
        if (deleted > 0) {
            LOG.info("Removed {} task assignment rows for terminal job {}", deleted, jobId);
        }
    }

    /**
     * C1-006 (plan 2510 adjudication 7, R01 form-A periodic cleanup): one
     * bounded batch pass over {@code nop_stream_task_assignment} using the R01
     * combined predicate -
     * <pre>
     *   (job_id IN terminalJobIds                -- in-process terminal whitelist, exact
     *    OR assigned_at &lt; assignedBefore          -- assigned_at age TTL fallback (crash orphans)
     *   ) AND job_id NOT IN activeJobIds         -- active-job hard protection (anti-join rejected;
     *                                             -- protection = active-job-set exclusion)
     * </pre>
     * Rows are picked with a LIMIT (delete-batch-size) and deleted per full key,
     * so no single statement touches an unbounded set. Caller passes an
     * assignedBefore cutoff of 0 to disable the TTL fallback branch.
     *
     * @return the number of rows deleted in this pass
     */
    public int cleanupTaskAssignments(java.util.Set<String> terminalJobIds,
                                      java.util.Set<String> activeJobIds,
                                      long assignedBefore, int deleteBatchSize) {
        if (!taskAssignmentTableExists()) {
            return 0;
        }
        if (deleteBatchSize <= 0) {
            throw new IllegalArgumentException("deleteBatchSize must be > 0: "
                    + deleteBatchSize);
        }
        if (terminalJobIds.isEmpty() && assignedBefore <= 0) {
            return 0;
        }

        StringBuilder where = new StringBuilder(" WHERE (");
        List<Object> params = new ArrayList<>();
        boolean hasTerminal = !terminalJobIds.isEmpty();
        if (hasTerminal) {
            where.append("job_id IN (").append(placeholders(terminalJobIds.size())).append(")");
            params.addAll(terminalJobIds);
        }
        if (assignedBefore > 0) {
            if (hasTerminal) {
                where.append(" OR ");
            }
            where.append("assigned_at < ?");
            params.add(assignedBefore);
        }
        where.append(")");
        if (!activeJobIds.isEmpty()) {
            where.append(" AND job_id NOT IN (").append(placeholders(activeJobIds.size())).append(")");
            params.addAll(activeJobIds);
        }

        int deleted = 0;
        while (deleted < deleteBatchSize) {
            int limit = deleteBatchSize - deleted;
            List<Object> selectParams = new ArrayList<>(params);
            selectParams.add(limit);
            SQL selectSql = SQL.begin().name("selectCleanupTaskAssignments").querySpace(querySpace)
                    .sql("SELECT job_id, vertex_id, subtask_index, attempt_number FROM " + TASK_ASSIGNMENT_TABLE
                            + where + " ORDER BY assigned_at ASC LIMIT ?", selectParams.toArray())
                    .end();

            List<Object[]> keys = new ArrayList<>();
            jdbcTemplate.executeQuery(selectSql, dataSet -> {
                for (IDataRow row : dataSet) {
                    keys.add(new Object[]{row.getString(0), row.getString(1), row.getInt(2), row.getInt(3)});
                }
                return null;
            });
            if (keys.isEmpty()) {
                break;
            }
            for (Object[] key : keys) {
                SQL deleteSql = SQL.begin().name("cleanupTaskAssignmentRow").querySpace(querySpace)
                        .sql("DELETE FROM " + TASK_ASSIGNMENT_TABLE
                                + " WHERE job_id = ? AND vertex_id = ? AND subtask_index = ? AND attempt_number = ?",
                                key)
                        .end();
                deleted += (int) jdbcTemplate.executeUpdate(deleteSql);
            }
            if (keys.size() < limit) {
                break;
            }
        }
        if (deleted > 0) {
            LOG.info("Periodic assignment ledger cleanup deleted {} rows "
                    + "(terminalWhitelist={}, ttlCutoff={}, activeProtected={})",
                    deleted, terminalJobIds.size(), assignedBefore, activeJobIds.size());
        }
        return deleted;
    }

    /**
     * Audit 2026-12-30 (runtime finding 4): registry-level view of jobs that have a
     * registered coordinator — ANY hosting process, not just this JVM. The
     * assignment-ledger TTL cleanup previously derived its active-job protection set
     * from the LOCAL OpsJobManager map only, so in a multi-process deployment sharing
     * the registry, another process's sweeper deleted assignment rows of jobs this
     * process was actively hosting (breaking attempt-history preservation and seeding
     * {@code seedAttemptCountersFromRegistryLocked} from partial history on
     * re-activation). Consumers union this set with their local running jobs — the
     * extra rows for jobs whose coordinator process died without a takeover only
     * DELAY cleanup (宁长勿短 discipline), they never delete live rows.
     */
    public java.util.Set<String> listCoordinatorJobIds() {
        if (!coordinatorTableExists()) {
            return java.util.Set.of();
        }
        SQL sql = SQL.begin().name("listCoordinatorJobIds").querySpace(querySpace)
                .sql("SELECT job_id FROM " + COORDINATOR_TABLE)
                .end();
        java.util.Set<String> jobIds = new java.util.HashSet<>();
        jdbcTemplate.executeQuery(sql, dataSet -> {
            for (IDataRow row : dataSet) {
                jobIds.add(row.getString(0));
            }
            return null;
        });
        return jobIds;
    }

    private static String placeholders(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('?');
        }
        return sb.toString();
    }

    // ---- Table initialization ----

    private boolean coordinatorTableExists() {
        return tableExists(COORDINATOR_TABLE);
    }

    private boolean nodeTableExists() {
        return tableExists(NODE_TABLE);
    }

    private boolean taskAssignmentTableExists() {
        return tableExists(TASK_ASSIGNMENT_TABLE);
    }

    private boolean tableExists(String tableName) {
        try {
            return jdbcTemplate.existsTable(querySpace, tableName);
        } catch (Exception e) {
            LOG.debug("Failed to check table existence: {}", tableName, e);
            return false;
        }
    }

    private void ensureTables() {
        if (tablesInitialized) {
            return;
        }
        synchronized (this) {
            if (tablesInitialized) {
                return;
            }

            // Create missing tables. NOTE: an existing database takes this
            // branch too (e.g. only the node table predates WI6), so the
            // instance_id upgrade migration below must run OUTSIDE the
            // early-return path — it is not part of createNodeTable().
            if (!coordinatorTableExists() || !nodeTableExists() || !taskAssignmentTableExists()) {
                jdbcTemplate.txn().runInTransaction(querySpace, TransactionPropagation.REQUIRED, txn -> {
                    createCoordinatorTable();
                    createNodeTable();
                    createTaskAssignmentTable();
                    return null;
                });
            }

            // F-nop-stream-runtime-01: upgrade migration for a pre-WI6 node
            // table (no instance_id column). Runs on EVERY ensureTables pass,
            // including the legacy-database path that skips table creation.
            migrateNodeTableInstanceIdColumn();

            tablesInitialized = true;
        }
    }

    private void createCoordinatorTable() {
        if (coordinatorTableExists()) {
            return;
        }

        // Stage 42: use CREATE TABLE IF NOT EXISTS so multiple JVMs sharing one
        // H2 AUTO_SERVER DB do not race the check-then-create window. The
        // pre-existing JVM creates the table; concurrent peers no-op.
        String ddl = "CREATE TABLE IF NOT EXISTS " + COORDINATOR_TABLE + " (" +
                "job_id VARCHAR(255) NOT NULL, " +
                "coordinator_id VARCHAR(255) NOT NULL, " +
                "fencing_token VARCHAR(255) NOT NULL, " +
                "registered_at BIGINT NOT NULL, " +
                "PRIMARY KEY (job_id)" +
                ")";

        SQL sql = SQL.begin().name("createCoordinatorTable").querySpace(querySpace)
                .sql(ddl).end();
        jdbcTemplate.executeUpdate(sql);
        LOG.info("Created table {}", COORDINATOR_TABLE);
    }

    private void createNodeTable() {
        if (nodeTableExists()) {
            return;
        }

        // Stage 42: IF NOT EXISTS so concurrent JVMs do not race.
        String ddl = "CREATE TABLE IF NOT EXISTS " + NODE_TABLE + " (" +
                "node_id VARCHAR(255) NOT NULL, " +
                "endpoint VARCHAR(512) NOT NULL, " +
                "capacity INT NOT NULL DEFAULT 1, " +
                "registered_at BIGINT NOT NULL, " +
                "last_heartbeat_at BIGINT NOT NULL, " +
                "lease_expire_at BIGINT NOT NULL DEFAULT 0, " +
                "instance_id VARCHAR(64) DEFAULT '', " +
                "PRIMARY KEY (node_id)" +
                ")";

        SQL sql = SQL.begin().name("createNodeTable").querySpace(querySpace)
                .sql(ddl).end();
        jdbcTemplate.executeUpdate(sql);

        try {
            SQL idxSql = SQL.begin().name("createNodeLeaseIdx").querySpace(querySpace)
                    .sql("CREATE INDEX IF NOT EXISTS idx_node_lease_expire ON " + NODE_TABLE + " (lease_expire_at)")
                    .end();
            jdbcTemplate.executeUpdate(idxSql);
        } catch (Exception e) {
            LOG.debug("Index idx_node_lease_expire may already exist, ignoring", e);
        }

        LOG.info("Created table {}", NODE_TABLE);
    }

    /**
     * WI6 node-replacement recovery upgrade migration: adds the instance_id
     * column to a {@code nop_stream_node} table created before WI6. Must be
     * idempotent and run even when the table already exists (the legacy
     * database path), otherwise the first {@code getActiveNodes()} /
     * {@code registerNode()} / {@code renewLease()} after an upgrade fails on
     * the missing column (F-nop-stream-runtime-01).
     *
     * <p>Dialect-aware DDL: H2 / PostgreSQL accept
     * {@code ADD COLUMN IF NOT EXISTS}; MySQL-family dialects do not, so the
     * column existence is probed first (JDBC metadata via
     * {@link IJdbcTemplate#existsColumn}) and a plain {@code ADD COLUMN} is
     * emitted only when the column is missing. A migration failure is logged
     * at WARN with the full cause — never silently swallowed at DEBUG.
     */
    private void migrateNodeTableInstanceIdColumn() {
        if (!nodeTableExists()) {
            // createNodeTable() creates the table with the column included.
            return;
        }
        try {
            if (jdbcTemplate.existsColumn(querySpace, null, NODE_TABLE, "instance_id")) {
                return;
            }
        } catch (Exception e) {
            LOG.warn("Upgrade migration: failed to probe the instance_id column on {} "
                    + "- attempting the dialect ALTER anyway", NODE_TABLE, e);
        }

        IDialect dialect = jdbcTemplate.getDialectForQuerySpace(querySpace);
        String ddl = buildAddInstanceIdColumnSql(dialect, NODE_TABLE);
        try {
            SQL alterSql = SQL.begin().name("alterNodeTableInstanceId").querySpace(querySpace)
                    .sql(ddl).end();
            jdbcTemplate.executeUpdate(alterSql);
            LOG.info("Upgrade migration applied: added instance_id column to {} (dialect={})",
                    NODE_TABLE, dialect.getName());
        } catch (Exception e) {
            // Loud, actionable failure: without the column every node query/write fails.
            LOG.warn("Upgrade migration FAILED: could not add the missing instance_id column to {} "
                    + "(dialect={}, ddl={}) - getActiveNodes/registerNode/renewLease will keep failing "
                    + "until the column exists", NODE_TABLE, dialect.getName(), ddl, e);
        }
    }

    /**
     * Builds the dialect-specific {@code ALTER TABLE ... ADD COLUMN instance_id}
     * DDL. Dialects that support {@code IF NOT EXISTS} (H2, PostgreSQL, ...)
     * get the conditional form; MySQL-family dialects get the plain form and
     * rely on the caller's column-existence probe.
     */
    static String buildAddInstanceIdColumnSql(IDialect dialect, String tableName) {
        String name = dialect == null || dialect.getName() == null
                ? "" : dialect.getName().toLowerCase();
        boolean supportsIfNotExists = !(name.contains("mysql") || name.contains("mariadb")
                || name.contains("oracle") || name.contains("mssql")
                || name.contains("sqlserver") || name.contains("tdengine"));
        if (supportsIfNotExists) {
            return "ALTER TABLE " + tableName + " ADD COLUMN IF NOT EXISTS instance_id VARCHAR(64) DEFAULT ''";
        }
        return "ALTER TABLE " + tableName + " ADD COLUMN instance_id VARCHAR(64) DEFAULT ''";
    }

    private void createTaskAssignmentTable() {
        if (taskAssignmentTableExists()) {
            return;
        }

        // G56: PRIMARY KEY now includes attempt_number so the table preserves
        // full attempt history (each (job, vertex, subtask) row is unique per
        // attempt rather than per task).
        // Stage 42: IF NOT EXISTS so concurrent JVMs do not race.
        String ddl = "CREATE TABLE IF NOT EXISTS " + TASK_ASSIGNMENT_TABLE + " (" +
                "job_id VARCHAR(255) NOT NULL, " +
                "vertex_id VARCHAR(255) NOT NULL, " +
                "subtask_index INT NOT NULL, " +
                "node_id VARCHAR(255) NOT NULL, " +
                "attempt_id VARCHAR(255) NOT NULL, " +
                "fencing_token VARCHAR(255) NOT NULL, " +
                "assigned_at BIGINT NOT NULL, " +
                "attempt_number INT NOT NULL DEFAULT 1, " +
                "PRIMARY KEY (job_id, vertex_id, subtask_index, attempt_number)" +
                ")";

        SQL sql = SQL.begin().name("createTaskAssignmentTable").querySpace(querySpace)
                .sql(ddl).end();
        jdbcTemplate.executeUpdate(sql);

        try {
            SQL idxSql = SQL.begin().name("createTaskNodeIdx").querySpace(querySpace)
                    .sql("CREATE INDEX IF NOT EXISTS idx_task_node ON " + TASK_ASSIGNMENT_TABLE + " (node_id)")
                    .end();
            jdbcTemplate.executeUpdate(idxSql);
        } catch (Exception e) {
            LOG.debug("Index idx_task_node may already exist, ignoring", e);
        }

        LOG.info("Created table {}", TASK_ASSIGNMENT_TABLE);
    }

    // ---- Row mappers ----

    private CoordinatorInfo mapCoordinatorInfo(IDataSet dataSet) {
        for (IDataRow row : dataSet) {
            return new CoordinatorInfo(
                    row.getString(0),
                    row.getString(1),
                    parseFencingEpoch(row.getString(2)),
                    getLong(row, 3)
            );
        }
        return null;
    }

    private LeaseInfo mapLeaseInfo(IDataSet dataSet) {
        for (IDataRow row : dataSet) {
            long leaseExpireAt = getLong(row, 2);
            long now = CoreMetrics.currentTimeMillis();
            boolean active = leaseExpireAt > now;
            return new LeaseInfo(
                    row.getString(0),
                    getLong(row, 1),
                    leaseExpireAt,
                    active
            );
        }
        return null;
    }

    private NodeInfo mapNodeInfoFromRow(IDataRow row) {
        NodeInfo info = new NodeInfo(
                row.getString(0),
                row.getString(1),
                row.getInt(2),
                getLong(row, 3),
                getLong(row, 4)
        );
        info.setInstanceId(row.getString(5));
        return info;
    }

    private TaskAssignment mapTaskAssignment(IDataSet dataSet) {
        for (IDataRow row : dataSet) {
            return mapTaskAssignmentRow(row);
        }
        return null;
    }

    private TaskAssignment mapTaskAssignmentRow(IDataRow row) {
        return new TaskAssignment(
                row.getString(0),
                row.getString(1),
                row.getInt(2),
                row.getString(3),
                row.getString(4),
                parseFencingEpoch(row.getString(5)),
                getLong(row, 6),
                getInt(row, 7)
        );
    }

    /**
     * Stage 39 (Decision 2, Option B): parse the persisted VARCHAR fencing value
     * back into a long. The value is always {@code String.valueOf(long)} (a single
     * numeric value) for rows written after Stage 39. Legacy rows written by the
     * pre-Stage-39 composite-String representation cannot be meaningfully parsed
     * to a monotonic long and are reported as epoch 0 with a warning (#24 —
     * observable, not silently swallowed).
     */
    private long parseFencingEpoch(String stored) {
        if (stored == null || stored.isEmpty()) {
            return 0L;
        }
        try {
            return Long.parseLong(stored.trim());
        } catch (NumberFormatException e) {
            LOG.warn("Unparseable legacy fencing_token value '{}' (pre-Stage-39 composite String); "
                    + "treating as epoch 0", stored);
            return 0L;
        }
    }

    private int getInt(IDataRow row, int index) {
        Object val = row.getObject(index);
        if (val instanceof Number) {
            return ((Number) val).intValue();
        }
        return 0;
    }

    private long getLong(IDataRow row, int index) {
        Object val = row.getObject(index);
        if (val instanceof Number) {
            return ((Number) val).longValue();
        }
        return 0L;
    }

    private <T> T queryFirst(SQL sql, Function<IDataSet, T> mapper) {
        return jdbcTemplate.executeQuery(sql, mapper);
    }
}
