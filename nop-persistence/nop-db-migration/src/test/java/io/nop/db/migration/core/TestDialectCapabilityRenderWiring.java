/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.dao.DaoErrors;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.db.migration.render.MigrationRenderer;
import io.nop.db.migration.render.RenameColumnHandler;
import io.nop.orm.ddl.DdlSqlCreator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI16 plan 2678 Phase 3 接线验证：能力位 / xlib 模板取代精确名分支后的运行时行为。
 *
 * <p>所有方言实例经 {@link DialectManager}（dialect model 装载路径）取得，禁止反射
 * setter 伪造能力位：{@code alterColumnRequiresFullDefinition=true} 的负例由
 * {@code mysql.dialect.xml} 的显式取值驱动，{@code false} 路径由 h2 驱动；
 * {@code renameColumn} 的方言覆盖/关断完全由 {@code ddl_*.xlib} 表达。</p>
 */
public class TestDialectCapabilityRenderWiring {

    /** D4(a) 已实测覆盖方言（与被删除的名字门集合一致；h2gis 经 h2 继承）。 */
    private static final List<String> COVERED = Arrays.asList(
            "mysql", "mariadb", "postgresql", "oracle", "h2", "duckdb", "h2gis");

    @BeforeAll
    public static void init() {
        io.nop.core.initialize.CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        io.nop.core.initialize.CoreInitialization.destroy();
    }

    private MigrationRenderer rendererFor(IDialect dialect) {
        MigrationContext context = new MigrationContext();
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        return new MigrationRenderer(new MigrationEngine().getHandlerRegistry(), context, dialect);
    }

    private AlterColumnChange alterColumnNullableOnly(String id) {
        AlterColumnChange change = new AlterColumnChange();
        change.setId(id);
        change.setType("alterColumn");
        change.setTableName("t_cap");
        change.setColumnName("c");
        change.setNewNullable(false);
        return change;
    }

    private RenameColumnChange renameColumn(String id) {
        RenameColumnChange change = new RenameColumnChange();
        change.setId(id);
        change.setType("renameColumn");
        change.setTableName("t_cap");
        change.setColumnName("old_col");
        change.setNewColumnName("new_col");
        return change;
    }

    /**
     * 能力位 false 路径（h2，dialect.xml 显式取值）：按面变更（无 newType，仅
     * nullability）放行渲染，调用链连通由真实方言文件取值驱动。
     */
    @Test
    void testAlterColumnPartialChangeRendersOnCapabilityFalseDialect() {
        IDialect h2 = DialectManager.instance().getDialect("h2");
        assertFalse(Boolean.TRUE.equals(h2.getDialectModel().getFeatures()
                .getAlterColumnRequiresFullDefinition()));

        List<MigrationStatement> statements = rendererFor(h2)
                .render(alterColumnNullableOnly("ac-h2-partial"), "1.0.0", 0);

        assertFalse(statements.isEmpty());
        assertTrue(statements.stream().allMatch(s -> s.getKind() == MigrationStatementKind.DDL));
    }

    /**
     * 能力位 true 负例（mysql，dialect model 装载路径，非反射）：缺 newType 的
     * nullability 变更必须类型化响亮失败（F3 语义不变）。
     */
    @Test
    void testAlterColumnCapabilityTrueDialectRequiresNewType() {
        IDialect mysql = DialectManager.instance().getDialect("mysql");
        assertEquals(Boolean.TRUE, mysql.getDialectModel().getFeatures()
                .getAlterColumnRequiresFullDefinition(), "mysql.dialect.xml must declare true");

        NopException error = assertThrows(NopException.class,
                () -> rendererFor(mysql).render(alterColumnNullableOnly("ac-mysql-neg"), "1.0.0", 0));

        // plan Phase 3: the F3 pre-check throws ERR_DB_MIGRATION_EXECUTION_FAILED and
        // the existing render path translates it to the unified capability error
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED.getErrorCode(),
                error.getErrorCode());
        assertEquals("alterColumn", error.getParam("capability"));
        assertNotNull(error.getCause(), "the F3 typed error must stay as the cause");
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED.getErrorCode(),
                ((NopException) error.getCause()).getErrorCode());
    }

    /**
     * 覆盖方言渲染真实语法（xlib 逐文件覆盖；h2gis 经 h2 继承获得）。
     */
    @Test
    void testRenameColumnCoveredDialectsRenderRealSyntax() {
        RenameColumnChange change = renameColumn("rc-covered");
        for (String name : COVERED) {
            IDialect dialect = DialectManager.instance().getDialect(name);
            String sql = RenameColumnHandler.buildRenameColumnSql(change, dialect);
            String normalized = sql.toLowerCase(java.util.Locale.ROOT).replace("  ", " ").trim();
            assertEquals("alter table t_cap rename column old_col to new_col", normalized,
                    "unexpected renameColumn SQL for dialect " + name + ": " + sql);
        }
    }

    /**
     * mysql5.7 显式关断（D4 2a）：完整渲染调用链返回类型化
     * {@code DIALECT_UNSUPPORTED}，绝不静默渲染 mysql 的 RENAME COLUMN / CHANGE。
     */
    @Test
    void testRenameColumnMysql57FailsTypedThroughFullRenderChain() {
        IDialect mysql57 = DialectManager.instance().getDialect("mysql5.7");

        NopException error = assertThrows(NopException.class,
                () -> rendererFor(mysql57).render(renameColumn("rc-mysql57"), "1.0.0", 0));

        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED.getErrorCode(),
                error.getErrorCode());
        assertEquals("mysql5.7", error.getParam("dialectName"));
        assertEquals("renameColumn", error.getParam("capability"));
        assertEquals("rc-mysql57", error.getParam("changeId"));
        assertEquals("1.0.0", error.getParam("version"));
        assertNotNull(error.getCause(), "the template error must stay as the cause");
        assertEquals(DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode(),
                ((NopException) error.getCause()).getErrorCode());
    }

    /**
     * 未覆盖方言（mssql，基础最小标签）同走类型化失败；null 方言 fail closed。
     */
    @Test
    void testRenameColumnUncoveredDialectsFailTyped() {
        IDialect mssql = DialectManager.instance().getDialect("mssql");
        NopException error = assertThrows(NopException.class,
                () -> rendererFor(mssql).render(renameColumn("rc-mssql"), "1.0.0", 0));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED.getErrorCode(),
                error.getErrorCode());
        assertEquals("renameColumn", error.getParam("capability"));

        assertThrows(NopException.class,
                () -> RenameColumnHandler.buildRenameColumnSql(renameColumn("rc-null"), null),
                "null dialect must fail closed");
    }

    /**
     * DdlSqlCreator 直接入口与 handler 出口一致（xlib 单一事实，金样双断言的模板面）。
     */
    @Test
    void testRenameColumnGoldenSqlThroughDdlSqlCreator() {
        for (String name : COVERED) {
            IDialect dialect = DialectManager.instance().getDialect(name);
            String sql = DdlSqlCreator.forDialect(dialect).renameColumn("t_cap", "old_col", "new_col");
            assertTrue(sql.toLowerCase(java.util.Locale.ROOT).contains("rename column"),
                    "dialect " + name + " must render real rename syntax: " + sql);
        }
        NopException error = assertThrows(NopException.class,
                () -> DdlSqlCreator.forDialect("mysql5.7").renameColumn("t_cap", "old_col", "new_col"));
        assertEquals(DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode(), error.getErrorCode());
    }
}
