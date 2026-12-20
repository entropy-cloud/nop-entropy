package io.nop.ai.agent.message;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Plan 2650 Phase 1 (audit ai-small-platform F-01) — real-PostgreSQL poison
 * message pin. The H2 pin {@code TestDBMessageServiceAtomicDeadLetter_2584}
 * structurally cannot reproduce the defect: H2 throws
 * {@code SQLIntegrityConstraintViolationException} (the subtype the fix
 * catches) and rolls back only the failed statement, while pgjdbc throws a
 * plain {@code PSQLException} (SQLState 23505, NOT that subtype) and puts the
 * whole transaction into the aborted state — every subsequent statement fails
 * until rollback. Ruling (plan 2650): Testcontainers PostgreSQL, same
 * Docker-gate contract as {@code nop-message-kafka} KafkaBrokerE2ETest
 * (bounded probe + visibly-skipping assumeTrue).
 *
 * <p>Scenario (the defect): a DLQ row already exists (historical partial
 * INSERT-success/UPDATE-failure state) while the main row is still PENDING.
 * Pre-fix the DLQ INSERT hits the primary key, the catch misses (pgjdbc does
 * not map to SQLIntegrityConstraintViolationException), the aborted
 * transaction kills the following UPDATE, everything rolls back — the poison
 * message stays PENDING and is retried forever. Post-fix (savepoint-based
 * dedup) the message must advance to DEAD_LETTER.</p>
 */
public class TestDBMessageServiceDeadLetterPostgres_2650 {

    private static final String OPT_OUT_PROPERTY = "nop.test.agent.dlq.pg";
    private static final String REGISTRY_PROPERTY = "nop.test.agent.dlq.registry";
    private static final String REGISTRY_PREFIX =
            System.getProperty(REGISTRY_PROPERTY, "docker.m.daocloud.io/");

    private static final boolean OPTED_OUT =
            "false".equalsIgnoreCase(System.getProperty(OPT_OUT_PROPERTY, "true"));

    private static PostgreSQLContainer<?> postgres;

    /**
     * Bounded Docker probe (same rationale as KafkaBrokerE2ETest.detectDocker:
     * isDockerAvailable() can block forever on a half-hung docker socket).
     */
    static boolean detectDocker() {
        ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "docker-detect-dlq-pg");
            t.setDaemon(true);
            return t;
        });
        try {
            return executor.submit(() -> {
                try {
                    return DockerClientFactory.instance().isDockerAvailable();
                } catch (Throwable e) {
                    return false;
                }
            }).get(60, TimeUnit.SECONDS);
        } catch (TimeoutException | java.util.concurrent.ExecutionException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            executor.shutdownNow();
        }
    }

    private static boolean DOCKER_AVAILABLE;

    @BeforeAll
    static void startPostgres() {
        DOCKER_AVAILABLE = detectDocker();
        if (OPTED_OUT) {
            return;
        }
        assumeTrue(DOCKER_AVAILABLE,
                "docker unavailable: real-PostgreSQL DLQ pin gated off (SKIP is visible by design)");
        postgres = new PostgreSQLContainer<>(DockerImageName
                .parse(REGISTRY_PREFIX + "postgres:16-alpine").asCompatibleSubstituteFor("postgres"));
        postgres.start();
    }

    @AfterAll
    static void stopPostgres() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    private DBMessageService svc;

    @BeforeEach
    void assumeGates() {
        assumeTrue(!OPTED_OUT,
                "opted out via -D" + OPT_OUT_PROPERTY + "=false (visible skip by design)");
        assumeTrue(DOCKER_AVAILABLE,
                "docker unavailable: real-PostgreSQL DLQ pin gated off (SKIP is visible by design)");
        assumeTrue(DOCKER_AVAILABLE,
                "docker unavailable: real-PostgreSQL DLQ pin gated off (SKIP is visible by design)");
        createPgSchema();
        svc = new DBMessageService(new JdbcDataSourceAdapter(postgres), "pin-dlq-pg-2650");
        svc.start();
    }

    @AfterEach
    void tearDown() {
        if (svc != null) {
            svc.close();
        }
    }

    /**
     * PG-native schema (TEXT instead of the H2-flavored CLOB in
     * AiAgentMessageTable DDL). AiAgentMessageTable's own CREATE TABLE IF NOT
     * EXISTS statements then no-op inside svc.start().
     */
    private void createPgSchema() {
        try (Connection conn = DriverManager.getConnection(postgres.getJdbcUrl(),
                postgres.getUsername(), postgres.getPassword());
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS " + AiAgentMessageTable.TABLE_NAME + " ("
                    + AiAgentMessageTable.COL_SID + " VARCHAR(32) NOT NULL, "
                    + AiAgentMessageTable.COL_TOPIC + " VARCHAR(200) NOT NULL, "
                    + AiAgentMessageTable.COL_MESSAGE_BODY + " TEXT NOT NULL, "
                    + AiAgentMessageTable.COL_STATUS + " INTEGER NOT NULL DEFAULT "
                    + AiAgentMessageTable.STATUS_PENDING + ", "
                    + AiAgentMessageTable.COL_CONSUMER_ID + " VARCHAR(100), "
                    + AiAgentMessageTable.COL_CREATED_AT + " TIMESTAMP NOT NULL, "
                    + AiAgentMessageTable.COL_CLAIMED_AT + " TIMESTAMP, "
                    + AiAgentMessageTable.COL_CONSUMED_AT + " TIMESTAMP, "
                    + AiAgentMessageTable.COL_TENANT_ID + " VARCHAR(100), "
                    + AiAgentMessageTable.COL_DELIVERY_ATTEMPTS + " INTEGER NOT NULL DEFAULT 0, "
                    + AiAgentMessageTable.COL_CLAIM_GEN + " INTEGER NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (" + AiAgentMessageTable.COL_SID + "))");
            st.execute(AiAgentMessageTable.DDL_CREATE_INDEX);
            st.execute("CREATE TABLE IF NOT EXISTS " + AiAgentMessageTable.DLQ_TABLE_NAME + " ("
                    + AiAgentMessageTable.COL_DLQ_SID + " VARCHAR(32) NOT NULL, "
                    + AiAgentMessageTable.COL_DLQ_TOPIC + " VARCHAR(200) NOT NULL, "
                    + AiAgentMessageTable.COL_DLQ_MESSAGE_BODY + " TEXT NOT NULL, "
                    + AiAgentMessageTable.COL_DLQ_FAIL_REASON + " VARCHAR(500), "
                    + AiAgentMessageTable.COL_DLQ_ATTEMPTS + " INTEGER NOT NULL DEFAULT 0, "
                    + AiAgentMessageTable.COL_DLQ_CREATED_AT + " TIMESTAMP NOT NULL, "
                    + AiAgentMessageTable.COL_DLQ_TENANT_ID + " VARCHAR(100), "
                    + "PRIMARY KEY (" + AiAgentMessageTable.COL_DLQ_SID + "))");
            st.execute("DELETE FROM " + AiAgentMessageTable.TABLE_NAME);
            st.execute("DELETE FROM " + AiAgentMessageTable.DLQ_TABLE_NAME);
        } catch (SQLException e) {
            throw new IllegalStateException("failed to create PG schema", e);
        }
    }

    private void insertMessageRow(String sid, String topic, int status) throws Exception {
        try (Connection conn = DriverManager.getConnection(postgres.getJdbcUrl(),
                postgres.getUsername(), postgres.getPassword());
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO " + AiAgentMessageTable.TABLE_NAME
                             + " (SID, TOPIC, MESSAGE_BODY, STATUS, CREATED_AT, DELIVERY_ATTEMPTS, CLAIM_GEN)"
                             + " VALUES (?, ?, ?, ?, ?, 0, 0)")) {
            ps.setString(1, sid);
            ps.setString(2, topic);
            ps.setString(3, "{\"payload\":\"pin\"}");
            ps.setInt(4, status);
            ps.setTimestamp(5, new Timestamp(System.currentTimeMillis()));
            ps.executeUpdate();
        }
    }

    private void insertDlqRow(String sid, String topic) throws Exception {
        try (Connection conn = DriverManager.getConnection(postgres.getJdbcUrl(),
                postgres.getUsername(), postgres.getPassword());
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO " + AiAgentMessageTable.DLQ_TABLE_NAME
                             + " (SID, TOPIC, MESSAGE_BODY, FAIL_REASON, ATTEMPTS, CREATED_AT)"
                             + " VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, sid);
            ps.setString(2, topic);
            ps.setString(3, "{\"payload\":\"pin\"}");
            ps.setString(4, "historical partial dead-letter");
            ps.setInt(5, 3);
            ps.setTimestamp(6, new Timestamp(System.currentTimeMillis()));
            ps.executeUpdate();
        }
    }

    private int messageStatus(String sid) throws Exception {
        try (Connection conn = DriverManager.getConnection(postgres.getJdbcUrl(),
                postgres.getUsername(), postgres.getPassword());
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT STATUS FROM " + AiAgentMessageTable.TABLE_NAME + " WHERE SID = ?")) {
            ps.setString(1, sid);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "message row must exist");
                return rs.getInt(1);
            }
        }
    }

    /**
     * Plan 2650 Phase 1 red pin: pre-existing DLQ row + PENDING main row on
     * real PostgreSQL. Post-fix the poison message must leave PENDING and land
     * in DEAD_LETTER (pre-fix it stays PENDING forever — that is the defect).
     */
    @Test
    void deadLetterWithPreExistingDlqRowAdvancesMainRowOnPostgres() throws Exception {
        String sid = "dlq-pg-sid-1";
        insertMessageRow(sid, "pin.pg", AiAgentMessageTable.STATUS_PENDING);
        insertDlqRow(sid, "pin.pg");

        svc.deadLetterForTest(sid, "pin.pg", 3, "delivery attempts exhausted: 3");

        assertEquals(AiAgentMessageTable.STATUS_DEAD_LETTER, messageStatus(sid),
                "poison message must leave PENDING on PostgreSQL even when the DLQ row "
                        + "already exists (pgjdbc SQLState 23505 is not "
                        + "SQLIntegrityConstraintViolationException, and PG aborts the "
                        + "transaction after the failed INSERT)");
    }

    /** Minimal DataSource view over the Testcontainers PostgreSQL instance. */
    private static final class JdbcDataSourceAdapter implements javax.sql.DataSource {
        private final PostgreSQLContainer<?> container;

        JdbcDataSourceAdapter(PostgreSQLContainer<?> container) {
            this.container = container;
        }

        @Override
        public Connection getConnection() throws SQLException {
            return DriverManager.getConnection(container.getJdbcUrl(),
                    container.getUsername(), container.getPassword());
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return getConnection();
        }

        @Override public java.io.PrintWriter getLogWriter() { return null; }
        @Override public void setLogWriter(java.io.PrintWriter out) { }
        @Override public void setLoginTimeout(int seconds) { }
        @Override public int getLoginTimeout() { return 0; }
        @Override public java.util.logging.Logger getParentLogger() {
            return java.util.logging.Logger.getGlobal();
        }
        @Override public <T> T unwrap(Class<T> iface) throws SQLException {
            throw new SQLException("not a wrapper");
        }
        @Override public boolean isWrapperFor(Class<?> iface) { return false; }
    }
}
