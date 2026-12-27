/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.sdk;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.SourceLocation;
import io.nop.core.lang.eval.IEvalAction;
import io.nop.core.lang.eval.IEvalScope;
import io.nop.core.lang.sql.SQL;
import io.nop.core.reflect.IClassModel;
import io.nop.core.reflect.ReflectionManager;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.executor.CustomChangeExecutor;
import io.nop.db.migration.model.CustomChange;
import io.nop.xlang.api.XLang;
import io.nop.xlang.api.XLangCompileTool;
import io.nop.xlang.ast.definition.ImportClassDefinition;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CUSTOM_CHANGE_IMPLEMENTATION_REQUIRED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestCustomChangeExecutorSdk extends AbstractMigrationTestCase {

    private final CustomChangeExecutor executor = new CustomChangeExecutor();

    private MigrationContext newMigrationContext() {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        // WI23 D1: customChange is a legacy form; the SDK tests exercise the
        // legacy compatibility path
        context.setParseMode(io.nop.db.migration.MigrationParseMode.LEGACY);
        return context;
    }

    @Test
    void testScopeInjectsSdkWithLegacyVariablesAndNoRawJdbcObject() {
        MigrationContext context = newMigrationContext();
        CustomChange change = new CustomChange();
        change.setId("cc-scope");

        Set<String> scopeKeys = new LinkedHashSet<>();
        List<Object> sdkValues = new ArrayList<>();
        List<Object> contexts = new ArrayList<>();
        List<Object> dialects = new ArrayList<>();
        List<Object> changes = new ArrayList<>();

        change.setImplementation(evalContext -> {
            IEvalScope scope = (IEvalScope) evalContext;
            scopeKeys.addAll(scope.keySet());
            sdkValues.add(scope.getLocalValue("sdk"));
            contexts.add(scope.getLocalValue("context"));
            dialects.add(scope.getLocalValue("dialect"));
            changes.add(scope.getLocalValue("change"));
            for (String key : scope.keySet()) {
                Object value = scope.getLocalValue(key);
                assertFalse(value instanceof Connection,
                        "scope variable " + key + " must not be a Connection");
                assertFalse(value instanceof DataSource,
                        "scope variable " + key + " must not be a DataSource");
            }
            return null;
        });

        executor.execute(change, context, dialect);

        assertEquals(Set.of("sdk", "context", "dialect", "change"), scopeKeys);
        assertTrue(sdkValues.get(0) instanceof IMigrationSdk);
        assertSame(context, ((IMigrationSdk) sdkValues.get(0)).getMigrationContext());
        assertSame(context, contexts.get(0));
        assertSame(dialect, dialects.get(0));
        assertSame(change, changes.get(0));
    }

    @Test
    void testXplRunsReadOnlyQueryThroughSdk() {
        MigrationContext context = newMigrationContext();
        CustomChange change = new CustomChange();
        change.setId("cc-xpl-query");
        change.setImplementation(compileXpl(
                "context.getLabels().add('sdk-query:' + sdk.getJdbcTemplate().findLong("
                        + "SQL.begin().sql('select 1').end(), 0L))"));

        executor.execute(change, context, dialect);

        assertEquals(List.of("sdk-query:1"), context.getLabels());
    }

    @Test
    void testEmptyImplementationFailsTypedInsteadOfSilentReturn() {
        CustomChange change = new CustomChange();
        change.setId("cc-empty");

        NopException e = assertThrows(NopException.class,
                () -> executor.execute(change, newMigrationContext(), dialect));
        assertEquals(ERR_DB_MIGRATION_CUSTOM_CHANGE_IMPLEMENTATION_REQUIRED.getErrorCode(),
                e.getErrorCode());
        assertEquals("cc-empty", e.getParam(DbMigrationErrors.ARG_CHANGE_ID));
    }

    private static IEvalAction compileXpl(String source) {
        // mirrors the migration parser: XPL bodies are compiled with unregistered scope
        // variables allowed, so 'sdk' / 'context' resolve dynamically at runtime. The
        // SQL import mirrors an <c:script> import declaration.
        XLangCompileTool tool = XLang.newCompileTool().allowUnregisteredScopeVar(true);
        IClassModel sqlClass = ReflectionManager.instance().loadClassModel(SQL.class.getName());
        tool.getScope().addImportedClass("SQL", new ImportClassDefinition(sqlClass));
        return tool.compileFullExpr(SourceLocation.fromPath("test-sdk.xpl"), source);
    }
}
