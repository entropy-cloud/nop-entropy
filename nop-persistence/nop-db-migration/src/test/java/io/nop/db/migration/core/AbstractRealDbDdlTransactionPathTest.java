/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import com.zaxxer.hikari.HikariDataSource;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.testcontainers.containers.JdbcDatabaseContainer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI17 Phase 4（plan 2679 D6）：{@code supportDdlTransaction} 真库双路径取证基类。
 *
 * <p>对每个候选方言（PostgreSQL / SQL Server）在真库上分别以显式能力位覆盖跑
 * {@code true}（事务路径）与 {@code false}（检查点路径）各一轮，失败注入覆盖两类：
 * DDL 语句失败与账本结果写失败（03 §八交接口径 5）。注入载体复用 H2
 * {@link TestMigrationDdlTransactionMatrix} 的既有 seam：账本写入包装器一次性失败
 * （{@link FailingLedgerStore}）+ {@link MigrationTransactionTestSupport#jdbcSeam}
 * 的方言解析覆盖——真库侧不新造注入机制（审查发现 9）。</p>
 *
 * <p>G-9 纪律：只有事务路径（失败注入零残留）与检查点路径（残留可检测、状态可读、
 * 不盲重放、不记成功）都绿，才允许翻转该方言 {@code dialect.xml} 取值；隐式提交方言
 * （H2 族 / MySQL 族 / Oracle 族）永不翻转。测试里的显式覆盖不等于生产取值翻转——
 * 生产取值由 {@link #expectedProductionDdlTransactionSupport()} 锁定并在翻转裁定后
 * 与 {@code dialect.xml} 同步更新。</p>
 *
 * <p>实测发现（Phase 4 五判据对照，2026-12-25）：PostgreSQL 的 true 路径上，createTable
 * 守卫的存在性探针（{@code JdbcTemplateImpl.existsTable} 的 {@code select 1 from t where 1=0}
 * 错误探测形态）在 REQUIRES_NEW unit 事务内运行，其 42P01 使 pg 事务进入 aborted 状态，
 * 随后的 CREATE TABLE 失败——失败发生在注入点之前，DDL 从未执行，「零残留」为空洞通过。
 * 因此 PostgreSQL 的判据 2（true 路径失败注入证明 DDL 回滚零残留）不成立，维持 false；
 * 翻转前置条件是存在性探针的事务安全化（successor）。SQL Server 的语句级错误不中止事务，
 * 注入点真实到达、已执行 DDL 真实回滚，判据 2/3 以真库证据成立（翻转裁定见 plan）。</p>
 *
 * <p>门控：子类以 {@code @Tag("db-migration-docker")} 标注（D4 属性间接口径），
 * 容器生命周期与 {@link AbstractRealDbMigrationMatrixTest} 同裁定：每类一容器，类内复用。
 * docker-enabled 运行内零跳过：容器启动失败 = 测试失败。</p>
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Execution(ExecutionMode.SAME_THREAD)
public abstract class AbstractRealDbDdlTransactionPathTest {

    protected static final String QUERY_SPACE = "default";

    private static final Duration CONTAINER_START_TIMEOUT = Duration.ofMinutes(15);

    /** 类内单例；{@code @Execution(SAME_THREAD)} 保证不同子类不并发覆写。 */
    private static volatile RealDb db;

    /** 启动子类容器并装配生产方言模型（经 {@link DialectManager} 装载，无反射伪造）。 */
    protected static void startRealDb(JdbcDatabaseContainer<?> container, String dialectName) {
        container.withStartupTimeout(CONTAINER_START_TIMEOUT).start();
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(container.getJdbcUrl());
        dataSource.setDriverClassName(container.getDriverClassName());
        dataSource.setUsername(container.getUsername());
        dataSource.setPassword(container.getPassword());
        dataSource.setMaximumPoolSize(4);
        JdbcFactory factory = new JdbcFactory();
        ITransactionTemplate transactionTemplate = factory.newTransactionTemplate(dataSource, dialectName);
        db = new RealDb(dataSource, factory.newJdbcTemplate(transactionTemplate), transactionTemplate,
                DialectManager.instance().getDialect(dialectName));
    }

    @BeforeAll
    static void initPlatform() {
        CoreInitialization.initialize();
    }

    @AfterAll
    static void stopRealDb() {
        RealDb current = db;
        db = null;
        if (current != null) {
            current.close();
        }
    }

    @AfterAll
    static void destroyPlatform() {
        CoreInitialization.destroy();
    }

    /**
     * 生产取值期望（与 {@code dialect.xml} / 03 §八取值表同步）：Phase 4 翻转裁定前为
     * {@code false}，五判据全过后 PostgreSQL / SQL Server 翻转为 {@code true}。
     */
    protected abstract boolean expectedProductionDdlTransactionSupport();

    /**
     * 守卫的存在性探针（{@code JdbcTemplateImpl.existsTable} 错误探测形态）是否使
     * REQUIRES_NEW unit 事务 aborted（PostgreSQL 现状 = true，mssql = false：语句级错误
     * 不中止事务）。true 时 true 路径的失败发生在账本写失败注入点之前，注入不可达——
     * 用例仍断言「unit 于注入前失败、零残留、FAILED、REQUIRES_NEW 已打开」，但该结果
     * 不构成判据 2 的翻转依据（plan 2679 Phase 4 五判据对照）。
     */
    protected boolean guardProbeAbortsUnitTransaction() {
        return false;
    }

    // ------------------------------------------------------------------
    // false 路径：DDL 失败注入 → 检查点协议，残留可检测、不盲重放、不记成功
    // ------------------------------------------------------------------

    @Test
    @Order(1)
    void testFalsePathCheckpointProtocolDetectsDdlFailureResidue() {
        assertEquals(expectedProductionDdlTransactionSupport(), dialect().isSupportDdlTransaction(),
                "the production dialect value matches the adjudicated expectation");

        Recording recording = recording(false);
        MigrationContext context = context(recording, migration("51.0.0",
                createTable("dt-false-ct", "dt_false_t"),
                sql("dt-false-broken", "CREATE TABLE dt_false_broken (id INT")));
        context.setFailFast(false);

        assertThrows(NopException.class, () -> engine().migrate(context));

        // 接线验证：false 路径不开任何 unit 事务（检查点协议，非 ITransactionTemplate 事务包裹）
        assertEquals(0, recording.recorder.getOpenedUnitCount(),
                "the false path registers no unit transaction: " + recording.events);
        assertTrue(recording.events.stream().noneMatch(event -> event.contains("REQUIRES_NEW")),
                "the false path is a suspended checkpoint scope: " + recording.events);

        // 残留可检测：隐式/自动提交的前缀 DDL 在新连接上可探针
        assertTrue(existsTable("dt_false_t"),
                "the auto-committed prefix DDL is a detectable residue");
        assertFalse(existsTable("dt_false_broken"), "the failing DDL never took effect");

        // 状态可读：RUNNING/DIRTY 终态由账本记录，永不记成功
        NopDbMigrationHistory row = history("51.0.0");
        assertNotNull(row);
        assertEquals(LedgerStates.DIRTY, row.getState(),
                "the false path marks the failed unit DIRTY for the checkpoint protocol");
        assertNotEquals(LedgerStates.SUCCEEDED, row.getState());
        List<NopDbMigrationChange> changes = changes("51.0.0", row.getAttempt());
        assertEquals(2, changes.size(), "intent/result rows are readable on a fresh connection");
        assertEquals(LedgerStates.SUCCEEDED, changes.get(0).getState());
        assertEquals(LedgerStates.FAILED, changes.get(1).getState());

        // 不盲重放：DIRTY 状态下的再次 migrate 是类型化拒绝，不是静默重执行
        MigrationContext replay = context(recording(false), migration("51.0.0",
                createTable("dt-false-ct", "dt_false_t"),
                sql("dt-false-broken", "CREATE TABLE dt_false_broken (id INT")));
        assertThrows(NopException.class, () -> engine().migrate(replay),
                "a DIRTY version must not be blindly replayed");
        assertEquals(LedgerStates.DIRTY, history("51.0.0").getState(),
                "the rejected replay leaves the DIRTY state untouched");
    }

    // ------------------------------------------------------------------
    // true 路径：DDL 失败注入 → REQUIRES_NEW 事务回滚，零残留
    // ------------------------------------------------------------------

    @Test
    @Order(2)
    void testTruePathTransactionUnitRollsBackDdlFailureToZeroResidue() {
        Recording recording = recording(true);
        MigrationContext context = context(recording, migration("52.0.0",
                createTable("dt-true-ct", "dt_true_t"),
                sql("dt-true-broken", "CREATE TABLE dt_true_broken (id INT")));
        // true 路径保持默认 failFast：unit 失败在 recordFailedUnit 后必须抛出（H2 先例口径）

        assertThrows(NopException.class, () -> engine().migrate(context));

        // 接线验证：true 路径确实经 ITransactionTemplate 打开 REQUIRES_NEW unit
        assertTrue(recording.recorder.getOpenedUnitCount() >= 1,
                "the true path opens a REQUIRES_NEW unit: " + recording.events);
        assertTrue(recording.events.stream().anyMatch(event -> event.contains("REQUIRES_NEW")),
                "the unit transaction event is recorded: " + recording.events);

        // 零残留：变更效果与账本半行都不存在（exists* 探针 + 账本查询双断言）
        assertFalse(existsTable("dt_true_t"),
                "the transactional DDL prefix is rolled back with the unit");
        assertFalse(existsTable("dt_true_broken"));
        assertEquals(0, changeRowCount("52.0.0"),
                "no half ledger row survives the rolled-back unit");

        // 失败由 unit 外的新 unit 记录为 FAILED（永不记成功、不留 RUNNING 未知态）
        NopDbMigrationHistory row = history("52.0.0");
        assertNotNull(row);
        assertEquals(LedgerStates.FAILED, row.getState(),
                "the failure is recorded by a unit outside the rolled-back unit");
        assertNotEquals(LedgerStates.SUCCEEDED, row.getState());
        assertNotEquals(LedgerStates.RUNNING, row.getState(),
                "a real transactional-DDL rollback leaves no unknown outcome");
    }

    // ------------------------------------------------------------------
    // true 路径：账本结果写失败注入 → 事务回滚，零残留，永不记成功
    // ------------------------------------------------------------------

    @Test
    @Order(3)
    void testTruePathLedgerWriteFailureLeavesZeroResidueNeverSuccess() {
        FailingLedgerStore store = new FailingLedgerStore(jdbc(), QUERY_SPACE);
        Recording recording = recording(true);
        MigrationContext context = context(recording, migration("53.0.0",
                createTable("dt-lw-ct", "dt_lw_t"),
                createTable("dt-lw-after", "dt_lw_after")));
        // true 路径保持默认 failFast（H2 先例口径）
        MigrationEngine failingEngine = engineWithStore(store);

        NopException error = assertThrows(NopException.class, () -> failingEngine.migrate(context));
        if (guardProbeAbortsUnitTransaction()) {
            // 判据 2 缺口的显式编码（非静默跳过）：unit 在注入点之前即因守卫探针 abort 事务而失败，
            // 本用例的真实回滚证据不可达，不构成翻转依据（plan 2679 Phase 4 执行记录）
            assertFalse(store.failed,
                    "the guard probe aborts the unit transaction before the ledger write: " + error);
        } else {
            assertTrue(store.failed, "the injection actually fired; actual typed error: " + error);
        }

        // 零残留：unit 内已执行的 DDL 前缀与账本半行随回滚消失
        assertTrue(recording.recorder.getOpenedUnitCount() >= 1,
                "the true path opened the unit transaction: " + recording.events);
        assertFalse(existsTable("dt_lw_t"),
                "the executed DDL is rolled back when its ledger result write fails");
        assertFalse(existsTable("dt_lw_after"), "no later change runs after the failure");
        assertEquals(0, changeRowCount("53.0.0"), "the intent row is rolled back");

        NopDbMigrationHistory row = history("53.0.0");
        assertNotNull(row);
        assertEquals(LedgerStates.FAILED, row.getState(),
                "the ledger write failure is recorded as FAILED outside the rolled-back unit");
        assertNotEquals(LedgerStates.SUCCEEDED, row.getState(),
                "a half-commit is never recorded as success");
    }

    // ------------------------------------------------------------------
    // false 路径：账本结果写失败注入 → RUNNING 意图行可检测，永不记成功
    // ------------------------------------------------------------------

    @Test
    @Order(4)
    void testFalsePathLedgerWriteFailureLeavesRunningNeverSuccess() {
        FailingLedgerStore store = new FailingLedgerStore(jdbc(), QUERY_SPACE);
        Recording recording = recording(false);
        MigrationContext context = context(recording, migration("54.0.0",
                createTable("dt-flw-ct", "dt_flw_t"),
                createTable("dt-flw-after", "dt_flw_after")));
        context.setFailFast(false);
        MigrationEngine failingEngine = engineWithStore(store);

        assertThrows(NopException.class, () -> failingEngine.migrate(context));
        assertTrue(store.failed, "the injection actually fired");

        // 半提交验收：账本结果写失败不得得到 SUCCEEDED，意图行在新连接上可读
        NopDbMigrationHistory row = history("54.0.0");
        assertNotNull(row);
        assertEquals(LedgerStates.RUNNING, row.getState(),
                "a result write failure leaves the intent row detectable");
        assertNotEquals(LedgerStates.SUCCEEDED, row.getState());
        List<NopDbMigrationChange> changeRows = changes("54.0.0", row.getAttempt());
        assertEquals(1, changeRows.size());
        assertEquals(LedgerStates.RUNNING, changeRows.get(0).getState());

        assertTrue(existsTable("dt_flw_t"), "the change itself executed");
        assertFalse(existsTable("dt_flw_after"), "no later change runs after a ledger write failure");
        assertEquals(0, recording.recorder.getOpenedUnitCount(),
                "the false path stays a checkpoint scope: " + recording.events);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static final class RealDb {
        final HikariDataSource dataSource;
        final IJdbcTemplate jdbc;
        final ITransactionTemplate transactionTemplate;
        final IDialect dialect;
        /** 当前用例的 seam（{@code jdbcSeam} 产物）：覆盖层只改该位查询。 */
        IJdbcTemplate seam;

        RealDb(HikariDataSource dataSource, IJdbcTemplate jdbc, ITransactionTemplate transactionTemplate,
               IDialect dialect) {
            this.dataSource = dataSource;
            this.jdbc = jdbc;
            this.transactionTemplate = transactionTemplate;
            this.dialect = dialect;
        }

        void close() {
            dataSource.close();
        }
    }

    private static final class Recording {
        final MigrationTransactionTestSupport.RecordingTransactionTemplate recorder;
        final List<String> events;

        Recording(MigrationTransactionTestSupport.RecordingTransactionTemplate recorder,
                  List<String> events) {
            this.recorder = recorder;
            this.events = events;
        }
    }

    private Recording recording(boolean ddlTransaction) {
        List<String> events = MigrationTransactionTestSupport.events();
        MigrationTransactionTestSupport.RecordingTransactionTemplate recorder =
                new MigrationTransactionTestSupport.RecordingTransactionTemplate(
                        db.transactionTemplate, events);
        IJdbcTemplate seam = MigrationTransactionTestSupport.jdbcSeam(db.jdbc, recorder,
                querySpace -> MigrationTransactionTestSupport.withDdlTransactionSupport(db.dialect,
                        ddlTransaction));
        db.seam = seam;
        return new Recording(recorder, events);
    }

    private MigrationContext context(Recording recording, DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(db.seam);
        context.setDialect(db.dialect);
        context.setQuerySpace(QUERY_SPACE);
        context.setInstalledBy("wi17-phase4-docker");
        // 失败注入迁移使用 <sql> 逃生舱（与 H2 双路径先例同口径）
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(List.of(migrations)));
        return context;
    }

    private MigrationEngine engine() {
        return new MigrationEngine();
    }

    private MigrationEngine engineWithStore(MigrationLedgerStore store) {
        return new MigrationEngine() {
            @Override
            protected MigrationHistoryManager newHistoryManager(MigrationContext migrationContext) {
                return new MigrationHistoryManager(migrationContext.getJdbcTemplate(),
                        migrationContext.getQuerySpace()) {
                    @Override
                    public MigrationLedgerStore getLedgerStore() {
                        return store;
                    }
                };
            }
        };
    }

    private IJdbcTemplate jdbc() {
        assertNotNull(db, "the container-backed RealDb is started by the subclass @BeforeAll");
        return db.jdbc;
    }

    private IDialect dialect() {
        return db.dialect;
    }

    private DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("wi17 phase4 dual-path " + version);
        migration.setChangeset(new ArrayList<>(List.of(changes)));
        return migration;
    }

    private CreateTableChange createTable(String id, String tableName) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(List.of(column));
        return change;
    }

    private SqlChange sql(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        return change;
    }

    private boolean existsTable(String table) {
        return db.jdbc.existsTable(QUERY_SPACE, table);
    }

    private NopDbMigrationHistory history(String version) {
        return new MigrationLedgerStore(db.jdbc, QUERY_SPACE).loadHistory(version);
    }

    private List<NopDbMigrationChange> changes(String version, int attempt) {
        return new MigrationLedgerStore(db.jdbc, QUERY_SPACE).loadChanges(version, attempt);
    }

    private int changeRowCount(String version) {
        Long count = db.jdbc.findLong(SQL.begin()
                .sql("select count(*) from nop_db_migration_change where version = ?", version)
                .end(), -1L);
        return count == null ? -1 : count.intValue();
    }

    @BeforeEach
    void resetLedgerAndResidue() {
        if (db == null) {
            return;
        }
        // 账本与上一用例的残留隔离（每用例独立版本，恢复门禁不得跨用例阻塞）
        if (db.jdbc.existsTable(QUERY_SPACE, "nop_db_migration_change")) {
            executeSql("DELETE FROM nop_db_migration_change");
        }
        if (db.jdbc.existsTable(QUERY_SPACE, "nop_db_migration_history")) {
            executeSql("DELETE FROM nop_db_migration_history");
        }
        for (String table : new String[]{"dt_false_t", "dt_true_t", "dt_lw_t", "dt_lw_after",
                "dt_flw_t", "dt_flw_after"}) {
            executeSql("DROP TABLE IF EXISTS " + table);
        }
    }

    private void executeSql(String sql) {
        db.jdbc.executeUpdate(SQL.begin().append(sql).end());
    }

    /**
     * Ledger access that fails exactly once when the success result of a change is written,
     * leaving the intent row as the detectable half-commit (审查发现 9：注入载体与 H2
     * {@link TestMigrationDdlTransactionMatrix} 的既有包装器同形）。
     */
    private static final class FailingLedgerStore extends MigrationLedgerStore {
        private boolean failed;

        FailingLedgerStore(IJdbcTemplate jdbcTemplate, String querySpace) {
            super(jdbcTemplate, querySpace);
        }

        @Override
        public void finishChange(NopDbMigrationChange row, String newState, Long executionTime,
                                 String errorCode, String errorMessage) {
            if (!failed && LedgerStates.SUCCEEDED.equals(newState)) {
                failed = true;
                throw new NopException(io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED);
            }
            super.finishChange(row, newState, executionTime, errorCode, errorMessage);
        }
    }
}
