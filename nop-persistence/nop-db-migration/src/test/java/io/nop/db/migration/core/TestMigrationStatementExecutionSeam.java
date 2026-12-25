/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.api.DdlStatement;
import io.nop.db.migration.api.DmlStatement;
import io.nop.db.migration.api.EqlStatement;
import io.nop.db.migration.api.IMigrationRenderer;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.executor.MigrationStatementExecutor;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The statement execution seam (D9/F19): it executes statements through
 * {@code IJdbcTemplate}, binds parameters through the {@code SQL} object, and
 * can not reach the renderer.
 */
class TestMigrationStatementExecutionSeam extends AbstractMigrationTestCase {

    private MigrationContext context;
    private MigrationRenderer renderer;
    private MigrationStatementExecutor statementExecutor;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        renderer = new MigrationRenderer(new MigrationEngine().getHandlerRegistry(), context, dialect);
        statementExecutor = new MigrationStatementExecutor();
    }

    @Test
    void testExecutionSeamCanNotReachTheRenderer() {
        for (Field field : MigrationStatementExecutor.class.getDeclaredFields()) {
            assertFalse(isRenderer(field.getType()),
                    "the execution seam must not hold a renderer: " + field.getName());
        }
        for (Method method : MigrationStatementExecutor.class.getDeclaredMethods()) {
            for (Class<?> parameterType : method.getParameterTypes()) {
                assertFalse(isRenderer(parameterType),
                        "the execution seam must not accept a renderer: " + method.getName());
            }
        }
    }

    private static boolean isRenderer(Class<?> type) {
        return IMigrationRenderer.class.isAssignableFrom(type)
                || type.getSimpleName().contains("Renderer");
    }

    @Test
    void testExecutedStatementsEqualRendererOutput() {
        List<MigrationStatement> statements = renderer.render(createTable("seam-1"), "1.0.0", 0);
        List<String> executed = new ArrayList<>();
        IJdbcTemplate recording = recordingJdbcTemplate(executed);
        context.setJdbcTemplate(recording);

        statementExecutor.executeAll(statements, context);

        List<String> rendered = statements.stream()
                .map(statement -> ((DdlStatement) statement).getSql())
                .toList();
        assertEquals(rendered, executed,
                "the executed statement list must be exactly the rendered list (A9)");
        assertTrue(jdbcTemplate.existsTable("default", "t_seam"));
    }

    @Test
    void testParametersAreBoundThroughTheSqlObject() {
        executeSql("CREATE TABLE t_param (id INT)");

        statementExecutor.execute(new DmlStatement("INSERT INTO t_param (id) VALUES (?)",
                List.of(7), "change-param", false), context);

        jdbcTemplate.executeQuery(SQL.begin().append("SELECT id FROM t_param").end(), dataSet -> {
            for (io.nop.dataset.IDataRow row : dataSet) {
                assertEquals(7, row.getInt(0));
            }
            return null;
        });
    }

    @Test
    void testEqlStatementExecutionWithoutOrmTemplateIsTyped() {
        // WI18 D1/D4: the executor EQL branch only runs through the ORM template;
        // a direct call without one is the same typed rejection as the plan phase
        NopException error = assertThrows(NopException.class,
                () -> statementExecutor.execute(new EqlStatement("SELECT 1", List.of()), context));
        assertEquals(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(), error.getErrorCode());
    }

    private IJdbcTemplate recordingJdbcTemplate(List<String> executed) {
        return (IJdbcTemplate) Proxy.newProxyInstance(IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("executeUpdate") && args != null && args.length == 1
                            && args[0] instanceof SQL) {
                        executed.add(((SQL) args[0]).getText());
                    }
                    try {
                        return method.invoke(jdbcTemplate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static CreateTableChange createTable(String id) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName("t_seam");
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.VARCHAR);
        column.setSize(36);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(List.of(column));
        return change;
    }
}
