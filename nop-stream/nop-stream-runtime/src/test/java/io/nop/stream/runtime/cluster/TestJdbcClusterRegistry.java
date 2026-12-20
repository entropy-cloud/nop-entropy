/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.cluster;

import io.nop.commons.util.StringHelper;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestJdbcClusterRegistry {

    private static HikariDataSource dataSource;
    private IJdbcTemplate jdbcTemplate;
    private JdbcClusterRegistry registry;

    @BeforeAll
    static void initAll() {
        CoreInitialization.initialize();
        dataSource = new HikariDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setJdbcUrl("jdbc:h2:mem:" + StringHelper.generateUUID() + ";MODE=MySQL");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        dataSource.setMaximumPoolSize(4);
    }

    @AfterAll
    static void destroyAll() {
        if (dataSource != null) {
            dataSource.close();
        }
        CoreInitialization.destroy();
    }

    @BeforeEach
    void setUp() {
        JdbcFactory factory = new JdbcFactory();
        jdbcTemplate = factory.newJdbcTemplate(factory.newTransactionTemplate(dataSource));

        // Drop tables to start clean
        dropTableSilently("nop_stream_task_assignment");
        dropTableSilently("nop_stream_node");
        dropTableSilently("nop_stream_coordinator");

        registry = new JdbcClusterRegistry(jdbcTemplate);
    }

    private void dropTableSilently(String tableName) {
        try {
            SQL dropSql = SQL.begin().sql("DROP TABLE IF EXISTS " + tableName).end();
            jdbcTemplate.executeUpdate(dropSql);
        } catch (Exception ignored) {
            // Best-effort cleanup before each test; table may not exist on first run.
        }
    }

    // ---- Coordinator tests ----

    @Test
    void testRegisterAndGetCoordinator() {
        registry.registerCoordinator("job-1", "coord-1", 1L);

        CoordinatorInfo info = registry.getActiveCoordinator("job-1");
        assertNotNull(info);
        assertEquals("job-1", info.getJobId());
        assertEquals("coord-1", info.getCoordinatorId());
        assertEquals(1L, info.getFencingEpoch());
        assertTrue(info.getRegisteredAt() > 0);
    }

    @Test
    void testRegisterCoordinatorOverwrite() {
        registry.registerCoordinator("job-1", "coord-1", 1L);
        registry.registerCoordinator("job-1", "coord-2", 2L);

        CoordinatorInfo info = registry.getActiveCoordinator("job-1");
        assertNotNull(info);
        assertEquals("coord-2", info.getCoordinatorId());
        assertEquals(2L, info.getFencingEpoch());
    }

    @Test
    void testGetCoordinatorNotFound() {
        CoordinatorInfo info = registry.getActiveCoordinator("nonexistent");
        assertNull(info);
    }

    @Test
    void testMultipleJobsHaveSeparateCoordinators() {
        registry.registerCoordinator("job-1", "coord-1", 1L);
        registry.registerCoordinator("job-2", "coord-2", 2L);

        CoordinatorInfo info1 = registry.getActiveCoordinator("job-1");
        assertNotNull(info1);
        assertEquals("coord-1", info1.getCoordinatorId());

        CoordinatorInfo info2 = registry.getActiveCoordinator("job-2");
        assertNotNull(info2);
        assertEquals("coord-2", info2.getCoordinatorId());
    }

    // ---- Node registration tests ----

    @Test
    void testRegisterAndGetNode() {
        registry.registerNode("node-1", "host1:8080", 10);

        LeaseInfo lease = registry.getNodeLease("node-1");
        assertNotNull(lease);
        assertEquals("node-1", lease.getNodeId());
    }

    @Test
    void testRegisterNodeUpdate() {
        registry.registerNode("node-1", "host1:8080", 10);
        registry.registerNode("node-1", "host1:9090", 20);

        // Node should be updated (reregistered)
        LeaseInfo lease = registry.getNodeLease("node-1");
        assertNotNull(lease);
        assertEquals("node-1", lease.getNodeId());
    }

    @Test
    void testGetNodeLeaseNotRegistered() {
        LeaseInfo lease = registry.getNodeLease("nonexistent");
        assertNull(lease);
    }

    // ---- Lease tests ----

    @Test
    void testRenewLease() {
        registry.registerNode("node-1", "host1:8080", 10);

        boolean renewed = registry.renewLease("node-1", 30000);
        assertTrue(renewed);

        LeaseInfo lease = registry.getNodeLease("node-1");
        assertNotNull(lease);
        assertEquals("node-1", lease.getNodeId());
        assertTrue(lease.isActive());
        assertTrue(lease.getLeaseExpireAt() > System.currentTimeMillis());
    }

    @Test
    void testRenewLeaseNonExistentNode() {
        boolean renewed = registry.renewLease("nonexistent", 30000);
        assertFalse(renewed);
    }

    @Test
    void testGetActiveNodesEmpty() {
        List<NodeInfo> nodes = registry.getActiveNodes();
        assertNotNull(nodes);
        assertTrue(nodes.isEmpty());
    }

    @Test
    void testGetActiveNodesWithValidLease() {
        registry.registerNode("node-1", "host1:8080", 10);
        registry.renewLease("node-1", 60000);

        registry.registerNode("node-2", "host2:8080", 5);
        registry.renewLease("node-2", 60000);

        List<NodeInfo> activeNodes = registry.getActiveNodes();
        assertEquals(2, activeNodes.size());
    }

    @Test
    void testGetActiveNodesExcludesExpiredLease() {
        registry.registerNode("node-1", "host1:8080", 10);
        // Renew with a very short timeout that immediately expires
        registry.renewLease("node-1", -1);

        List<NodeInfo> activeNodes = registry.getActiveNodes();
        assertTrue(activeNodes.isEmpty());
    }

    // ---- Task assignment tests ----

    @Test
    void testAssignAndGetTask() {
        registry.registerCoordinator("job-1", "coord-1", 1L);
        registry.assignTask("job-1", "vertex-1", 0, "node-1", "attempt-1", 1L);

        TaskAssignment assignment = registry.getTaskAssignment("job-1", "vertex-1", 0);
        assertNotNull(assignment);
        assertEquals("job-1", assignment.getJobId());
        assertEquals("vertex-1", assignment.getVertexId());
        assertEquals(0, assignment.getSubtaskIndex());
        assertEquals("node-1", assignment.getNodeId());
        assertEquals("attempt-1", assignment.getAttemptId());
        assertEquals(1L, assignment.getFencingEpoch());
        assertTrue(assignment.getAssignedAt() > 0);
    }

    @Test
    void testAssignTaskPreservesAttemptHistory() {
        // G56: assignTask no longer overwrites; it appends to attempt history.
        registry.assignTask("job-1", "vertex-1", 0, "node-1", "attempt-1", 1L, 1);
        registry.assignTask("job-1", "vertex-1", 0, "node-2", "attempt-2", 2L, 2);

        // Latest = attempt 2
        TaskAssignment latest = registry.getTaskAssignment("job-1", "vertex-1", 0);
        assertNotNull(latest);
        assertEquals("node-2", latest.getNodeId());
        assertEquals("attempt-2", latest.getAttemptId());
        assertEquals(2L, latest.getFencingEpoch());
        assertEquals(2, latest.getAttemptNumber());

        // Full history preserved
        List<TaskAssignment> history = registry.getAttemptHistory("job-1", "vertex-1", 0);
        assertEquals(2, history.size());
        assertEquals(1, history.get(0).getAttemptNumber());
        assertEquals(2, history.get(1).getAttemptNumber());
    }

    @Test
    void testAttemptHistoryEmptyForUnknownTask() {
        List<TaskAssignment> history = registry.getAttemptHistory("nope", "nope", 99);
        assertNotNull(history);
        assertTrue(history.isEmpty());
    }

    @Test
    void testGetTaskAssignmentNotFound() {
        TaskAssignment assignment = registry.getTaskAssignment("nonexistent", "vertex-1", 0);
        assertNull(assignment);
    }

    @Test
    void testRemoveTaskAssignment() {
        registry.assignTask("job-1", "vertex-1", 0, "node-1", "attempt-1", 1L);
        assertNotNull(registry.getTaskAssignment("job-1", "vertex-1", 0));

        registry.removeTaskAssignment("job-1", "vertex-1", 0);
        assertNull(registry.getTaskAssignment("job-1", "vertex-1", 0));
    }

    @Test
    void testRemoveNonExistentTaskAssignment() {
        assertDoesNotThrow(() -> registry.removeTaskAssignment("nonexistent", "vertex-1", 0));
    }

    @Test
    void testMultipleSubtaskAssignments() {
        registry.assignTask("job-1", "vertex-1", 0, "node-1", "attempt-1", 1L);
        registry.assignTask("job-1", "vertex-1", 1, "node-2", "attempt-1", 1L);
        registry.assignTask("job-1", "vertex-1", 2, "node-1", "attempt-1", 1L);

        TaskAssignment a0 = registry.getTaskAssignment("job-1", "vertex-1", 0);
        assertNotNull(a0);
        assertEquals("node-1", a0.getNodeId());

        TaskAssignment a1 = registry.getTaskAssignment("job-1", "vertex-1", 1);
        assertNotNull(a1);
        assertEquals("node-2", a1.getNodeId());

        TaskAssignment a2 = registry.getTaskAssignment("job-1", "vertex-1", 2);
        assertNotNull(a2);
        assertEquals("node-1", a2.getNodeId());
    }

    @Test
    void testRemoveOnlyOneSubtaskAssignment() {
        registry.assignTask("job-1", "vertex-1", 0, "node-1", "attempt-1", 1L);
        registry.assignTask("job-1", "vertex-1", 1, "node-2", "attempt-1", 1L);

        registry.removeTaskAssignment("job-1", "vertex-1", 0);

        assertNull(registry.getTaskAssignment("job-1", "vertex-1", 0));
        assertNotNull(registry.getTaskAssignment("job-1", "vertex-1", 1));
    }

    // ---- End-to-end scenario ----

    @Test
    void testFullClusterLifecycle() {
        // 1. Register coordinator
        registry.registerCoordinator("job-e2e", "coord-e2e", 1L);
        CoordinatorInfo coord = registry.getActiveCoordinator("job-e2e");
        assertNotNull(coord);
        assertEquals("coord-e2e", coord.getCoordinatorId());

        // 2. Register nodes
        registry.registerNode("node-a", "10.0.0.1:8080", 4);
        registry.registerNode("node-b", "10.0.0.2:8080", 8);

        // 3. Renew leases
        assertTrue(registry.renewLease("node-a", 30000));
        assertTrue(registry.renewLease("node-b", 30000));

        // 4. Verify active nodes
        List<NodeInfo> activeNodes = registry.getActiveNodes();
        assertEquals(2, activeNodes.size());

        // 5. Assign tasks (G56: explicit attempt numbers)
        registry.assignTask("job-e2e", "source", 0, "node-a", "att-1", 1L, 1);
        registry.assignTask("job-e2e", "source", 1, "node-b", "att-1", 1L, 1);
        registry.assignTask("job-e2e", "sink", 0, "node-a", "att-1", 1L, 1);

        // 6. Verify assignments
        assertNotNull(registry.getTaskAssignment("job-e2e", "source", 0));
        assertNotNull(registry.getTaskAssignment("job-e2e", "source", 1));
        assertNotNull(registry.getTaskAssignment("job-e2e", "sink", 0));

        // 7. Reassign a task (failover scenario) — append new attempt
        registry.assignTask("job-e2e", "source", 1, "node-a", "att-2", 2L, 2);
        TaskAssignment reassigned = registry.getTaskAssignment("job-e2e", "source", 1);
        assertNotNull(reassigned);
        assertEquals("node-a", reassigned.getNodeId());
        assertEquals("att-2", reassigned.getAttemptId());
        assertEquals(2L, reassigned.getFencingEpoch());
        assertEquals(2, reassigned.getAttemptNumber());

        // Attempt history preserves both attempts
        List<TaskAssignment> source1History = registry.getAttemptHistory("job-e2e", "source", 1);
        assertEquals(2, source1History.size());

        // 8. Remove completed task
        registry.removeTaskAssignment("job-e2e", "sink", 0);
        assertNull(registry.getTaskAssignment("job-e2e", "sink", 0));

        // 9. Coordinator takeover
        registry.registerCoordinator("job-e2e", "coord-e2e-new", 3L);
        CoordinatorInfo newCoord = registry.getActiveCoordinator("job-e2e");
        assertNotNull(newCoord);
        assertEquals("coord-e2e-new", newCoord.getCoordinatorId());
    }

    // ---- F-nop-stream-runtime-01: upgrade migration of a legacy node table ----

    private void createLegacySchemaTables() {
        jdbcTemplate.executeUpdate(SQL.begin().name("createLegacyNodeTable")
                .sql("CREATE TABLE nop_stream_node (" +
                        "node_id VARCHAR(255) NOT NULL, " +
                        "endpoint VARCHAR(512) NOT NULL, " +
                        "capacity INT NOT NULL DEFAULT 1, " +
                        "registered_at BIGINT NOT NULL, " +
                        "last_heartbeat_at BIGINT NOT NULL, " +
                        "lease_expire_at BIGINT NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY (node_id))").end());
        jdbcTemplate.executeUpdate(SQL.begin().name("createLegacyCoordinatorTable")
                .sql("CREATE TABLE nop_stream_coordinator (" +
                        "job_id VARCHAR(255) NOT NULL, " +
                        "coordinator_id VARCHAR(255) NOT NULL, " +
                        "fencing_token VARCHAR(255) NOT NULL, " +
                        "registered_at BIGINT NOT NULL, " +
                        "PRIMARY KEY (job_id))").end());
        jdbcTemplate.executeUpdate(SQL.begin().name("createLegacyTaskAssignmentTable")
                .sql("CREATE TABLE nop_stream_task_assignment (" +
                        "job_id VARCHAR(255) NOT NULL, " +
                        "vertex_id VARCHAR(255) NOT NULL, " +
                        "subtask_index INT NOT NULL, " +
                        "node_id VARCHAR(255) NOT NULL, " +
                        "attempt_id VARCHAR(255) NOT NULL, " +
                        "fencing_token VARCHAR(255) NOT NULL, " +
                        "assigned_at BIGINT NOT NULL, " +
                        "PRIMARY KEY (job_id, vertex_id, subtask_index))").end());
    }

    @Test
    void testLegacySchemaWithoutInstanceIdColumnUpgrades() {
        // Preset a pre-WI6 database: all three tables exist, node has NO instance_id
        // column. Before the fix ensureTables() early-returned and the first
        // registerNode/getActiveNodes failed on the missing column.
        createLegacySchemaTables();
        assertFalse(jdbcTemplate.existsColumn("default", null, "nop_stream_node", "instance_id"));

        JdbcClusterRegistry legacyRegistry = new JdbcClusterRegistry(jdbcTemplate);
        legacyRegistry.registerNode("node-legacy", "10.0.0.9:8080", 2, "inst-legacy-1");

        assertTrue(jdbcTemplate.existsColumn("default", null, "nop_stream_node", "instance_id"),
                "upgrade migration must add the missing instance_id column");
        List<NodeInfo> nodes = legacyRegistry.getActiveNodes();
        assertEquals(1, nodes.size());
        assertEquals("node-legacy", nodes.get(0).getNodeId());
        assertEquals("inst-legacy-1", nodes.get(0).getInstanceId());
    }

    @Test
    void testLegacyNodeTableRenewLeaseAfterUpgrade() {
        createLegacySchemaTables();
        JdbcClusterRegistry legacyRegistry = new JdbcClusterRegistry(jdbcTemplate);
        legacyRegistry.registerNode("node-legacy", "10.0.0.9:8080", 2, "inst-legacy-1");
        assertTrue(legacyRegistry.renewLease("node-legacy", 30000L, "inst-legacy-1"));
    }

    // ---- Dialect-specific migration DDL (plan 2648 Phase 2: no real MySQL required) ----

    @Test
    void testDialectSpecificAddInstanceIdColumnSql() {
        IDialect mysql = DialectManager.instance().getDialect("mysql");
        IDialect mariadb = DialectManager.instance().getDialect("mariadb");
        IDialect h2 = DialectManager.instance().getDialect("h2");
        IDialect postgres = DialectManager.instance().getDialect("postgresql");

        // MySQL family: no ADD COLUMN IF NOT EXISTS - caller probes first, then plain ALTER.
        String mysqlSql = JdbcClusterRegistry.buildAddInstanceIdColumnSql(mysql, "nop_stream_node");
        assertFalse(mysqlSql.contains("IF NOT EXISTS"));
        assertTrue(mysqlSql.startsWith("ALTER TABLE nop_stream_node ADD COLUMN instance_id"));
        String mariadbSql = JdbcClusterRegistry.buildAddInstanceIdColumnSql(mariadb, "nop_stream_node");
        assertFalse(mariadbSql.contains("IF NOT EXISTS"));

        // H2 / PostgreSQL: conditional form is allowed.
        assertTrue(JdbcClusterRegistry.buildAddInstanceIdColumnSql(h2, "nop_stream_node")
                .contains("ADD COLUMN IF NOT EXISTS instance_id"));
        assertTrue(JdbcClusterRegistry.buildAddInstanceIdColumnSql(postgres, "nop_stream_node")
                .contains("ADD COLUMN IF NOT EXISTS instance_id"));
    }
}
