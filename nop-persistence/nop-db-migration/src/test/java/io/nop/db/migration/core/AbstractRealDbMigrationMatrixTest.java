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
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.DdlStatement;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationHistoryManager;
import io.nop.db.migration.core.MigrationInfoResult;
import io.nop.db.migration.core.MigrationInfoState;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.core.MigrationValidationResult;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.render.MigrationRenderer;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.ddl.model.DdlSequenceDef;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static io.nop.db.migration.DbMigrationErrors.ARG_CAPABILITY;
import static io.nop.db.migration.DbMigrationErrors.ARG_PROBLEM_CODES;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VALIDATION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI17 T3（plan 2679 D3/D5）：docker 真库矩阵基类。四个方言测试类（MySQL / PostgreSQL /
 * Oracle-free / SQL Server）各持有自己的容器，本基类持有共享的 11 变更链端到端 + 账本 +
 * rollback + 能力位探针 + info 抽验用例。
 *
 * <p>容器生命周期（D3 裁定）：每个测试类新建一个容器，类内全部用例复用；类结束后销毁，
 * 不引入跨测试类的共享容器。{@code TC_DAEMON=true} 是 jdbc:tc 驱动 URL 的参数，在显式
 * 容器 API 下不存在等价开关；类内复用 + 显式 start/stop 承担同一生命周期纪律（偏差已登记
 * plan 执行记录）。
 *
 * <p>门控（D4 裁定）：子类以 {@code @Tag("db-migration-docker")} 标注，surefire 以
 * {@code nop.test.docker.groups} / {@code nop.test.docker.excluded-groups} 属性间接过滤。
 * docker-enabled 运行内零跳过：容器启动失败 = 测试失败（响亮失败，无 assume / 无 @EnabledIf）。
 * 镜像名可用系统属性 {@code nop.test.docker.image.<dialect>} 覆盖（镜像源映射属执行期环境
 * 事实，默认值为 D3 锁定的官方镜像；这不是门控旋钮，默认构建不需要 docker）。
 *
 * <p>11 变更链的真库方言适配（D5）：基础模板对 renameTable 是类型化不支持（四方言金样均为
 * ERR_DB_MIGRATION_DIALECT_UNSUPPORTED，mssql 另有 renameColumn），因此真库链由 9 个全方言
 * 可执行变更 + 1 个 renameColumn 附加版本（mssql 除外）组成，renameTable / renameColumn 的
 * 类型化拒绝由独立探针用例在真库上断言——11 个格点在每方言都真实走到（执行或类型化错误），
 * 无静默跳过。
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Execution(ExecutionMode.SAME_THREAD)
public abstract class AbstractRealDbMigrationMatrixTest {

    protected static final String QUERY_SPACE = "default";
    protected static final String CHAIN_DIR = "/nop/db-migration/migrations-docker/chain";
    protected static final String CHAIN_RENAME_DIR = "/nop/db-migration/migrations-docker/chain-rename";
    protected static final String ROLLBACK_DIR = "/nop/db-migration/migrations-docker/rollback";
    protected static final String ROLLBACK_DESTRUCTIVE_DIR =
            "/nop/db-migration/migrations-docker/rollback-destructive";
    protected static final String TYPED_UNSUPPORTED_DIR =
            "/nop/db-migration/migrations-docker/typed-unsupported";
    protected static final String TYPED_UNSUPPORTED_MSSQL_DIR =
            "/nop/db-migration/migrations-docker/typed-unsupported-mssql";

    /**
     * D3 锁定的默认镜像（Phase 0 探测记录）：mysql 官方 8.0.36、postgres 官方 16.3-alpine、
     * gvenzl/oracle-free 23.5-slim、mcr mssql 2022-latest。mssql 的 :latest 只保留在 SQL Server
     * （nop-dao 先例形态，升级风险已在 plan 登记）。
     */
    private static final Duration CONTAINER_START_TIMEOUT = Duration.ofMinutes(15);

    /** 类内单例；{@code @Execution(SAME_THREAD)} + forkCount 隔离保证不同子类不并发覆写。 */
    private static volatile RealDb db;

    /**
     * 启动子类容器并按其 JDBC 信息装配 {@link IJdbcTemplate} / {@link ITransactionTemplate} /
     * 生产方言模型（经 {@link DialectManager} 装载，无反射伪造）。
     */
    protected static void startRealDb(JdbcDatabaseContainer<?> container, String dialectName) {
        container.withStartupTimeout(CONTAINER_START_TIMEOUT).start();
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(container.getJdbcUrl());
        dataSource.setDriverClassName(container.getDriverClassName());
        dataSource.setUsername(container.getUsername());
        dataSource.setPassword(container.getPassword());
        dataSource.setMaximumPoolSize(4);
        JdbcFactory factory = new JdbcFactory();
        // 显式指定生产方言：元数据/getTableMeta 的类型映射依赖 dialect，默认识别不可靠
        ITransactionTemplate transactionTemplate = factory.newTransactionTemplate(dataSource, dialectName);
        db = new RealDb(dataSource, factory.newJdbcTemplate(transactionTemplate), transactionTemplate,
                DialectManager.instance().getDialect(dialectName));
    }

    @AfterAll
    static void stopRealDb() {
        RealDb current = db;
        db = null;
        if (current != null) {
            current.close();
        }
    }

    @BeforeAll
    static void initPlatform() {
        CoreInitialization.initialize();
    }

    @AfterAll
    static void destroyPlatform() {
        CoreInitialization.destroy();
    }

    /**
     * 镜像源映射旋钮：默认值为 D3 锁定的官方镜像；本机 docker.io 直连不可达时以镜像源全名
     * 覆盖（Phase 0 探测口径），CI 默认不受影响。
     */
    protected static DockerImageName image(String propertyKey, String defaultImage, String compatibleName) {
        String raw = System.getProperty(propertyKey, defaultImage);
        return DockerImageName.parse(raw).asCompatibleSubstituteFor(compatibleName);
    }

    // ------------------------------------------------------------------
    // per-dialect expectations (T2 矩阵锁定值)
    // ------------------------------------------------------------------

    /** 真库链的迁移版本清单（renameColumn 附加版本只在支持它的方言出现）。 */
    protected List<String> chainVersions() {
        return List.of("1.0.0", "1.0.1", "1.0.2");
    }

    /** 真库链实际执行的变更总数（11 格点中减去类型化不支持的格点）。 */
    protected int expectedExecutedChangeCount() {
        return 10;
    }

    /** D5 能力位探针期望：alterColumnRequiresFullDefinition（mysql/mssql true）。 */
    protected abstract boolean expectedRequiresFullColumnDefinition();

    /** D5 能力位探针期望：supportSequence（postgresql/oracle true）。 */
    protected abstract boolean expectedSupportsSequence();

    /**
     * 类型化不支持探针（文件驱动）：版本 → 类型化不支持的变更。默认只有 renameTable
     * （基础模板不支持，T1 金样 .err 格点）；mssql 另有 renameColumn。探针迁移文件先
     * createTable 出被改对象再执行不支持变更，保证 rename 守卫处于「需要执行」象限，
     * 让类型化错误产生在渲染/执行层而不是守卫层。
     */
    protected java.util.LinkedHashMap<String, String> typedUnsupportedProbes() {
        java.util.LinkedHashMap<String, String> probes = new java.util.LinkedHashMap<>();
        probes.put("9.0.0", ChangeTypes.RENAME_TABLE);
        return probes;
    }

    protected List<String> probePaths() {
        return List.of(CHAIN_DIR, CHAIN_RENAME_DIR, TYPED_UNSUPPORTED_DIR);
    }

    protected List<String> chainPaths() {
        return List.of(CHAIN_DIR, CHAIN_RENAME_DIR);
    }

    // ------------------------------------------------------------------
    // T3-1：11 变更链端到端 + 账本 + 幂等 + validate（D5 第 1/2 项）
    // ------------------------------------------------------------------

    @Test
    @Order(1)
    void testFullStructuralChainExecutesEndToEndWithLedger() {
        MigrationResult result = engine().migrate(migrationContext(chainPaths()));
        assertTrue(result.isSuccess(), "the chain failed: " + result.getRecords());
        assertEquals(chainVersions().size(), result.getRecords().size(),
                "each chain version executed once");

        int succeeded = 0;
        for (String version : chainVersions()) {
            assertEquals(LedgerStates.SUCCEEDED, historyState(version),
                    "version " + version + " reaches SUCCEEDED");
            succeeded += changeCount(version, LedgerStates.SUCCEEDED);
        }
        assertEquals(expectedExecutedChangeCount(), succeeded,
                "every executable change is recorded as SUCCEEDED");

        // 接线验证：账本表经引擎的 IJdbcTemplate 接线真实存在
        assertTrue(jdbc().existsTable(QUERY_SPACE, "nop_db_migration_history"),
                "the history ledger table exists on the real database");
        assertTrue(jdbc().existsTable(QUERY_SPACE, "nop_db_migration_change"),
                "the change ledger table exists on the real database");

        // 重复 migrate 幂等（无 blind replay）
        MigrationResult replay = engine().migrate(migrationContext(chainPaths()));
        assertEquals(0, replay.getExecutedCount(), "a second migrate executes nothing");

        // validate 无 ERROR 级问题（破坏性 inverse 的 ROLLBACK_IMPOSSIBLE 是 WARN 级提示）
        MigrationValidationResult validation = engine().validate(migrationContext(chainPaths()));
        List<io.nop.db.migration.core.MigrationProblem> errors = new ArrayList<>();
        for (io.nop.db.migration.core.MigrationProblem problem : validation.getProblems()) {
            if (problem.getSeverity() == io.nop.db.migration.core.MigrationProblem.Severity.ERROR) {
                errors.add(problem);
            }
        }
        assertTrue(errors.isEmpty(), "validate reports no ERROR-level problems: " + errors);
    }

    // ------------------------------------------------------------------
    // T3-2：info 抽验（D5 第 5 项）
    // ------------------------------------------------------------------

    @Test
    @Order(2)
    void testInfoConsistentWithLedger() {
        MigrationInfoResult info = engine().info(migrationContext(chainPaths()));
        for (String version : chainVersions()) {
            assertEquals(MigrationInfoState.APPLIED, info.getState(version),
                    "info reports " + version + " as applied");
            assertNotNull(info.getEntry(version), "info carries the ledger entry for " + version);
        }
    }

    // ------------------------------------------------------------------
    // T3-3：rollback 往返 + 不可逆变更类型化拒绝（D5 第 3 项）
    // ------------------------------------------------------------------

    @Test
    @Order(3)
    void testRollbackRoundTripAndTypedIrreversibleRejection() {
        MigrationResult apply = engine().migrate(migrationContext(List.of(ROLLBACK_DIR)));
        assertTrue(apply.isSuccess(), "the rollback fixture failed: " + apply.getRecords());
        assertTrue(jdbc().existsTable(QUERY_SPACE, "tchain_rb"),
                "the rollback fixture table exists after apply");

        // dropColumn 的 inverse 是破坏性的：未显式 allowDestructiveRollback 被类型化拒绝
        MigrationContext plain = migrationContext(List.of(ROLLBACK_DIR));
        NopException rejection = assertThrows(NopException.class,
                () -> engine().rollback("2.0.0", plain),
                "rollback without the destructive opt-in is rejected");
        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(), rejection.getErrorCode(),
                "plain rejection error: " + rejection);

        // 可逆变更往返：apply -> rollback -> 结构等价（表消失 + 账本 ROLLED_BACK）
        MigrationContext destructive = migrationContext(List.of(ROLLBACK_DIR));
        destructive.setAllowDestructiveRollback(true);
        assertTrue(engine().rollback("2.0.0", destructive).isSuccess(),
                "the reversible rollback round trip succeeds");
        assertFalse(jdbc().existsTable(QUERY_SPACE, "tchain_rb"),
                "createTable -> dropTable restores the absence of the table");
        assertEquals(LedgerStates.ROLLED_BACK, historyState("2.0.0"),
                "the rolled back version is recorded as ROLLED_BACK");

        // 不可逆变更在真库上被类型化拒绝（D5 第 3 项）：在 2.0.0 已回滚后应用 3.0.x，
        // dropColumn 的 inverse 需要从 before-image 结构证据重建列定义，而真库元数据
        // 回读不足 → 即使显式 allowDestructiveRollback 也保持 ROLLBACK_IMPOSSIBLE
        MigrationResult destructiveApply = engine()
                .migrate(migrationContext(List.of(ROLLBACK_DESTRUCTIVE_DIR)));
        assertTrue(destructiveApply.isSuccess(),
                "the destructive fixture failed: " + destructiveApply.getRecords());
        MigrationContext plainIrreversible = migrationContext(List.of(ROLLBACK_DESTRUCTIVE_DIR));
        NopException plainRejection = assertThrows(NopException.class,
                () -> engine().rollback("3.0.1", plainIrreversible),
                "the irreversible rollback is rejected without the opt-in");
        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(),
                plainRejection.getErrorCode());
        MigrationContext optedIn = migrationContext(List.of(ROLLBACK_DESTRUCTIVE_DIR));
        optedIn.setAllowDestructiveRollback(true);
        NopException stillRejected = assertThrows(NopException.class,
                () -> engine().rollback("3.0.1", optedIn),
                "the irreversible rollback stays rejected with the opt-in");
        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(),
                stillRejected.getErrorCode());
    }

    // ------------------------------------------------------------------
    // T3-4：类型化不支持探针（D5 第 4 项，与 T1 金样一致的格点）
    // ------------------------------------------------------------------

    @Test
    @Order(4)
    void testTypedUnsupportedProbesFailOnRealDatabase() {
        for (java.util.Map.Entry<String, String> probe : typedUnsupportedProbes().entrySet()) {
            String version = probe.getKey();
            String capability = probe.getValue();
            MigrationContext context = migrationContext(probePaths());
            NopException error = assertThrows(NopException.class, () -> engine().migrate(context),
                    capability + " must be typed-unsupported on " + dialectName());
            assertTypedRejection(error, capability);
            if (!ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode().equals(error.getErrorCode())) {
                assertEquals(capability, error.getParam(ARG_CAPABILITY),
                        "the direct rejection names the capability");
            }
            assertRejectedInLedger(version);
        }
    }

    // ------------------------------------------------------------------
    // T3-5：能力位探针（D5 第 4 项）
    // ------------------------------------------------------------------

    @Test
    @Order(5)
    void testAlterColumnRequiresFullDefinitionCapabilityProbe() throws IOException {
        assertEquals(expectedRequiresFullColumnDefinition(),
                Boolean.TRUE.equals(dialect().getDialectModel().getFeatures()
                        .getAlterColumnRequiresFullDefinition()),
                "the production dialect model value matches the T2 locked expectation");

        executeSql("CREATE TABLE tchain_cap (id INTEGER NOT NULL, name VARCHAR(20) NOT NULL)");
        AlterColumnChange change = new AlterColumnChange();
        change.setId("t3-cap-alt");
        change.setType(ChangeTypes.ALTER_COLUMN);
        change.setTableName("tchain_cap");
        change.setColumnName("name");
        change.setNewNullable(true);

        String version = "8.0.0";
        MigrationContext context = probeContext(version, change);
        if (expectedRequiresFullColumnDefinition()) {
            NopException error = assertThrows(NopException.class, () -> engine().migrate(context),
                    "a nullability-only alter requires newType on " + dialectName());
            assertTrue(ERR_DB_MIGRATION_EXECUTION_FAILED.getErrorCode().equals(error.getErrorCode())
                            || (ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode()
                                    .equals(error.getErrorCode())
                            && String.valueOf(error.getParam(ARG_PROBLEM_CODES))
                                    .contains("DIALECT_UNSUPPORTED")),
                    "the nullability-only alter is typed-rejected at plan or render: " + error);
            assertRejectedInLedger(version);
            // 行为证据：NOT NULL 约束仍在，插 NULL 被真库拒绝
            assertThrows(RuntimeException.class,
                    () -> executeSql("INSERT INTO tchain_cap (id, name) VALUES (1, NULL)"),
                    "the column stays NOT NULL");
        } else {
            MigrationResult result = engine().migrate(context);
            assertTrue(result.isSuccess(), "the size-only alter succeeds: " + result.getRecords());
            assertEquals(LedgerStates.SUCCEEDED, historyState(version));
            assertEquals(1, changeCount(version, LedgerStates.SUCCEEDED));
            executeSql("INSERT INTO tchain_cap (id, name) VALUES (1, NULL)");
        }

        // 渲染层与 T1 金样一致（D5：确认渲染/计划阶段行为与金样一致）
        assertEquals(goldenBody(dialectName(), ChangeTypes.ALTER_COLUMN),
                renderGoldenText(goldenAlterColumnChange()),
                "the alterColumn render grid matches the frozen T1 golden");
    }

    @Test
    @Order(6)
    void testSequenceCapabilityProbeAtRenderLayer() {
        boolean productionValue = dialect().isSupportSequence();
        assertEquals(expectedSupportsSequence(), productionValue,
                "the production supportSequence value matches the T2 locked expectation");

        DdlSequenceDef sequence = new DdlSequenceDef("tchain_seq", 1L, 1);
        DdlSqlCreator creator = DdlSqlCreator.forDialect(dialect());
        if (productionValue) {
            String createSql = creator.createSequence(sequence);
            assertTrue(Objects.requireNonNull(createSql).contains("tchain_seq"),
                    "the sequence render is not empty");
            executeSql(createSql);
            executeSql(creator.dropSequence("tchain_seq"));
        } else {
            NopException error = assertThrows(NopException.class, () -> creator.createSequence(sequence),
                    "createSequence must be typed-unsupported on " + dialectName());
            assertEquals(io.nop.dao.DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode(),
                    error.getErrorCode());
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static final class RealDb {
        final HikariDataSource dataSource;
        final IJdbcTemplate jdbc;
        final ITransactionTemplate transactionTemplate;
        final IDialect dialect;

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

    private MigrationContext probeContext(String version, DbChangeModel change) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("wi17-t3 probe " + version);
        migration.setChangeset(new ArrayList<>(List.of(change)));

        MigrationContext context = migrationContext(new ArrayList<>());
        context.setMigrations(new ArrayList<>(List.of(migration)));
        return context;
    }

    protected MigrationContext migrationContext(List<String> paths) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbc());
        context.setDialect(dialect());
        context.setQuerySpace(QUERY_SPACE);
        context.setInstalledBy("wi17-t3-docker");
        // createView 的视图体走 <selectSql>（v1 语义，与 H2 端到端先例同构）：
        // 文件加载经 legacy 兼容档，链内全部变更仍是标准结构变更
        context.setParseMode(MigrationParseMode.LEGACY);
        context.setMigrationPaths(new ArrayList<>(paths));
        return context;
    }

    protected MigrationEngine engine() {
        return new MigrationEngine();
    }

    protected IJdbcTemplate jdbc() {
        return requireDb().jdbc;
    }

    protected ITransactionTemplate transactionTemplate() {
        return requireDb().transactionTemplate;
    }

    protected IDialect dialect() {
        return requireDb().dialect;
    }

    protected String dialectName() {
        return requireDb().dialect.getName();
    }

    /**
     * T3-4/T3-5 的计划阶段类型化断言（D5 第 4 项：缺 newType「计划阶段类型化失败」）：
     * 引擎把不可支持的组合作为 validation 阻断（problemCodes=[DIALECT_UNSUPPORTED]），
     * 渲染/执行层则直接抛 DIALECT_UNSUPPORTED——两种出口都是类型化拒绝，账本行为一致
     * （无 SUCCEEDED 行；FAILED 行或计划期拒绝的 seed 前缺失均合法）。
     */
    private void assertTypedRejection(NopException error, String capability) {
        boolean direct = ERR_DB_MIGRATION_DIALECT_UNSUPPORTED.getErrorCode().equals(error.getErrorCode());
        boolean viaValidation = ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode()
                .equals(error.getErrorCode())
                && String.valueOf(error.getParam(ARG_PROBLEM_CODES)).contains("DIALECT_UNSUPPORTED");
        assertTrue(direct || viaValidation,
                capability + " must be typed-rejected, got: " + error);
    }

    /** 计划期拒绝不落 FAILED 行（seed 前缺失），执行期拒绝落 FAILED 行——两者皆合法。 */
    private void assertRejectedInLedger(String version) {
        MigrationRecord row = new MigrationHistoryManager(jdbc(), QUERY_SPACE)
                .getMigrationByVersion(version);
        if (row != null) {
            assertEquals(LedgerStates.FAILED, row.getState(),
                    "a rejected version is recorded as FAILED: " + version);
            assertEquals(1, changeCount(version, LedgerStates.FAILED),
                    "the rejected change is recorded as FAILED");
        }
    }

    private static RealDb requireDb() {
        RealDb current = db;
        assertNotNull(current, "the container-backed RealDb is started by the subclass @BeforeAll");
        return current;
    }

    private String historyState(String version) {
        return new MigrationHistoryManager(jdbc(), QUERY_SPACE)
                .getMigrationByVersion(version).getState();
    }

    private int changeCount(String version, String state) {
        Long count = jdbc().findLong(SQL.begin()
                .sql("select count(*) from nop_db_migration_change where version = ? and state = ?",
                        version, state).end(), -1L);
        return count == null ? -1 : count.intValue();
    }

    protected void executeSql(String sql) {
        jdbc().executeUpdate(SQL.begin().append(sql).end());
    }

    private static AlterColumnChange goldenAlterColumnChange() {
        AlterColumnChange change = new AlterColumnChange();
        change.setId("gm-alt");
        change.setType(ChangeTypes.ALTER_COLUMN);
        change.setTableName("gm_t");
        change.setColumnName("name");
        change.setNewType(StdSqlType.VARCHAR);
        change.setNewSize(100);
        change.setNewNullable(false);
        return change;
    }

    /** 与 TestDdlRenderGoldenMatrix#rendererFor 同口径的渲染入口（执行共用 MigrationRenderer）。 */
    private String renderGoldenText(io.nop.db.migration.model.DbChangeModel change) {
        MigrationContext renderContext = new MigrationContext();
        renderContext.setDialect(dialect());
        renderContext.setQuerySpace(QUERY_SPACE);
        renderContext.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        MigrationRenderer renderer = new MigrationRenderer(engine().getHandlerRegistry(), renderContext,
                dialect());
        List<MigrationStatement> statements = renderer.render(change, "1.0.0", 0);
        assertFalse(statements.isEmpty(), "the renderer must return statements");
        StringBuilder sb = new StringBuilder();
        for (MigrationStatement statement : statements) {
            sb.append(statement instanceof DdlStatement ? ((DdlStatement) statement).getSql()
                    : statement.toString()).append('\n');
        }
        return sb.toString();
    }

    /** 金样正文（跳过 3 行 `-- ` 头）。 */
    private static String goldenBody(String dialect, String changeType) throws IOException {
        String path = "/golden/ddl-render/" + dialect + "/" + changeType + ".sql";
        try (java.io.InputStream in = AbstractRealDbMigrationMatrixTest.class
                .getResourceAsStream(path)) {
            assertNotNull(in, "the golden file exists on the test classpath: " + path);
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(text.contains("-- frozen golden"),
                    "the golden file carries the frozen header: " + path);
            int bodyStart = text.indexOf('\n', text.indexOf("-- frozen golden"));
            return text.substring(bodyStart + 1);
        }
    }
}
