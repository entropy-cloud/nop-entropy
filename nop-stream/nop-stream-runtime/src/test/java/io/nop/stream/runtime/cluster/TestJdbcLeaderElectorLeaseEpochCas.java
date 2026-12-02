package io.nop.stream.runtime.cluster;

import com.zaxxer.hikari.HikariDataSource;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.SQLException;

import static io.nop.dao.DaoErrors.ERR_SQL_DATA_ACCESS;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AR-12 regression pins (2026-12-01 audit, plan 2597 Phase 4): the leader
 * lease refresh is an EPOCH CAS.
 *
 * <p>Pre-fix the refresh WHERE was {@code leader_id}-only: a leader holding a
 * stale epoch could extend the lease across a concurrent {@code
 * restartElection()} epoch bump, blocking failover and leaving the node on an
 * obsolete epoch. Mutation note: removing {@code AND leader_epoch = ?} from
 * {@link JdbcLeaderElector#refreshLease} turns {@link #staleEpochRefreshMisses()}
 * red. The counter seed fallback pin covers the legacy-upgrade path where the
 * counter ROW is missing (0-row UPDATE previously fell through silently and a
 * later lease-row loss re-granted historical epochs).
 */
class TestJdbcLeaderElectorLeaseEpochCas {

    private static HikariDataSource dataSource;
    private static IJdbcTemplate jdbcTemplate;

    @BeforeAll
    static void initAll() {
        io.nop.core.initialize.CoreInitialization.initialize();
        dataSource = new HikariDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setJdbcUrl("jdbc:h2:mem:" + StringHelper.generateUUID() + ";MODE=MySQL");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
    }

    @AfterAll
    static void destroyAll() {
        if (dataSource != null) {
            dataSource.close();
        }
        io.nop.core.initialize.CoreInitialization.destroy();
    }

    private void createTables() {
        jdbcTemplate.executeUpdate(SQL.begin()
                .sql("CREATE TABLE IF NOT EXISTS nop_stream_leader ("
                        + "cluster_id VARCHAR(200) NOT NULL, leader_id VARCHAR(100) NOT NULL, "
                        + "leader_addr VARCHAR(100) NOT NULL, leader_epoch BIGINT NOT NULL, "
                        + "expire_at BIGINT NOT NULL, refresh_at BIGINT NOT NULL, "
                        + "elect_at BIGINT NOT NULL, app_name VARCHAR(100) NOT NULL, "
                        + "PRIMARY KEY (cluster_id))").end());
        jdbcTemplate.executeUpdate(SQL.begin()
                .sql("CREATE TABLE IF NOT EXISTS nop_stream_leader_epoch_counter ("
                        + "cluster_id VARCHAR(200) NOT NULL, next_epoch BIGINT NOT NULL, "
                        + "PRIMARY KEY (cluster_id))").end());
    }

    private JdbcLeaderElector newElector(String hostId) {
        JdbcFactory factory = new JdbcFactory();
        IJdbcTemplate template = factory.newJdbcTemplate(factory.newTransactionTemplate(dataSource));
        JdbcLeaderElector e = new JdbcLeaderElector(template);
        e.setClusterId("cas-cluster");
        e.setHostId(hostId);
        e.setLeaseMs(2000);
        e.setLeaseSafeGap(200);
        e.setAddr("localhost");
        e.setPort(0);
        return e;
    }

    private void seedLease(String leaderId, long epoch, long expireAt, long now) {
        // H2 MySQL mode has no MERGE..KEY; delete+insert keeps the seed simple.
        jdbcTemplate.executeUpdate(SQL.begin()
                .sql("DELETE FROM nop_stream_leader WHERE cluster_id = 'cas-cluster'").end());
        jdbcTemplate.executeUpdate(SQL.begin()
                .sql("INSERT INTO nop_stream_leader (cluster_id, leader_id, leader_addr, leader_epoch, "
                        + "expire_at, refresh_at, elect_at, app_name) "
                        + "VALUES ('cas-cluster', ?, 'localhost', ?, ?, ?, ?, ?)",
                        leaderId, epoch, expireAt, now, now, "test")
                .end());
    }

    @Test
    void staleEpochRefreshMisses() {
        JdbcFactory factory = new JdbcFactory();
        jdbcTemplate = factory.newJdbcTemplate(factory.newTransactionTemplate(dataSource));
        try {
            jdbcTemplate.executeUpdate(SQL.begin().sql("DROP TABLE IF EXISTS nop_stream_leader").end());
            jdbcTemplate.executeUpdate(SQL.begin().sql("DROP TABLE IF EXISTS nop_stream_leader_epoch_counter").end());
        } catch (Exception ignored) {
            // best-effort
        }

        createTables();
        JdbcLeaderElector elector = newElector("host-1");
        long now = System.currentTimeMillis();

        // Lease row at epoch 2 (a concurrent restartElection already bumped it);
        // the local leader still holds epoch 1.
        seedLease("host-1", 2L, now + 10_000L, now);

        // Stale-epoch refresh must affect ZERO rows (pre-fix: extended the new
        // epoch's lease, blocking failover).
        assertEquals(0L, elector.refreshLease(now, now + 2000L, 1L),
                "AR-12: a stale-epoch lease refresh must be a no-op (epoch CAS)");

        // The CURRENT epoch's refresh still succeeds.
        assertTrue(elector.refreshLease(now, now + 2000L, 2L) > 0,
                "the epoch-matching refresh must succeed");
    }

    @Test
    void counterSeedFallbackFillsMissingRowAheadOfGrant() {
        JdbcFactory factory = new JdbcFactory();
        jdbcTemplate = factory.newJdbcTemplate(factory.newTransactionTemplate(dataSource));
        try {
            jdbcTemplate.executeUpdate(SQL.begin().sql("DROP TABLE IF EXISTS nop_stream_leader_epoch_counter").end());
        } catch (Exception ignored) {
            // best-effort
        }

        // advanceCounterPast with a missing counter row seeds it AHEAD of the
        // granted epoch (legacy-upgrade path — previously a silent 0-row UPDATE
        // left the counter absent and fencing epochs could re-grant historical
        // values after a lease-row loss).
        createTables();
        JdbcLeaderElector elector = newElector("host-1");
        elector.advanceCounterPastForTest(7L);

        Long next = jdbcTemplate.executeQuery(SQL.begin().sql(
                "SELECT next_epoch FROM nop_stream_leader_epoch_counter WHERE cluster_id = 'cas-cluster'").end(),
                dataSet -> {
                    for (io.nop.dataset.IDataRow row : dataSet) {
                        return Long.valueOf(row.getLong(0));
                    }
                    return null;
                });
        org.junit.jupiter.api.Assertions.assertNotNull(next, "counter row must be seeded");
        assertTrue(next >= 8L, "counter must advance past the granted epoch, got " + next);
    }

    @Test
    void counterSeedNonDupKeyFailurePropagates() {
        RuntimeException nonDupFailure = new NopException(ERR_SQL_DATA_ACCESS,
                new SQLException("connection lost", "08006"));
        JdbcLeaderElector elector = newElectorWithSeedFailure(nonDupFailure);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> elector.advanceCounterPastForTest(7L),
                "AR-7/REG-10: non-duplicate-key seed failure must not be swallowed");
        assertSame(nonDupFailure, thrown);
    }

    @Test
    void counterSeedDuplicateKeyConflictIsBenign() {
        RuntimeException dupFailure = new NopException(ERR_SQL_DATA_ACCESS,
                new SQLException("duplicate key value violates unique constraint", "23505"));
        JdbcLeaderElector elector = newElectorWithSeedFailure(dupFailure);

        assertDoesNotThrow(() -> elector.advanceCounterPastForTest(7L),
                "AR-7/REG-10: duplicate-key race during counter seed must stay benign");
    }

    private JdbcLeaderElector newElectorWithSeedFailure(RuntimeException seedError) {
        IJdbcTemplate stub = (IJdbcTemplate) Proxy.newProxyInstance(
                IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("executeUpdate".equals(name) && args != null && args.length == 1 && args[0] instanceof SQL) {
                        SQL sql = (SQL) args[0];
                        if ("seedEpochCounter".equals(sql.getName())) {
                            throw seedError;
                        }
                        return 0L;
                    }
                    if ("getDialectForQuerySpace".equals(name)) {
                        return null;
                    }
                    throw new UnsupportedOperationException("Unexpected IJdbcTemplate call: " + name);
                });
        JdbcLeaderElector e = new JdbcLeaderElector(stub);
        e.setClusterId("cas-cluster");
        e.setHostId("host-1");
        return e;
    }
}
