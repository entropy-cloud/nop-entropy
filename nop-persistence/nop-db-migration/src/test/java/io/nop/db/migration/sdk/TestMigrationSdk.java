/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.sdk;

import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.core.MigrationContext;
import io.nop.orm.IOrmTemplate;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestMigrationSdk extends AbstractMigrationTestCase {

    private MigrationContext newMigrationContext() {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        return context;
    }

    @Test
    void testAccessorsDelegateToMigrationContext() {
        MigrationContext context = newMigrationContext();
        IMigrationSdk sdk = new MigrationSdk(context);

        assertSame(jdbcTemplate, sdk.getJdbcTemplate());
        assertSame(dialect, sdk.getDialect());
        assertSame(context, sdk.getMigrationContext());
        assertSame(transactionTemplate, sdk.getTransactionTemplate());
    }

    @Test
    void testGetOrmTemplateFailsTypedInsteadOfReturningNull() {
        IMigrationSdk sdk = new MigrationSdk(newMigrationContext());

        MigrationSdkUnsupportedException e = assertThrows(MigrationSdkUnsupportedException.class,
                sdk::getOrmTemplate);
        assertTrue(e instanceof UnsupportedOperationException);
        assertSame(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE, e.getErrorCode());
        assertTrue(e.getMessage().contains(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode()));
        assertTrue(e.getMessage().contains("querySpace=default"));
    }

    @Test
    void testGetOrmTemplateIsUsableWhenTheEntryPointSuppliesOne() {
        MigrationContext context = newMigrationContext();
        IOrmTemplate ormTemplate = (IOrmTemplate) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{IOrmTemplate.class},
                (proxy, method, args) -> null);
        context.setOrmTemplate(ormTemplate);

        assertSame(ormTemplate, new MigrationSdk(context).getOrmTemplate(),
                "an ORM-backed entry point is usable; only a missing runtime fails typed");
    }

    @Test
    void testInterfaceDeclaresOnlyTheFivePlatformAccessors() {
        Map<String, Class<?>> expected = new LinkedHashMap<>();
        expected.put("getJdbcTemplate", IJdbcTemplate.class);
        expected.put("getOrmTemplate", IOrmTemplate.class);
        expected.put("getTransactionTemplate", ITransactionTemplate.class);
        expected.put("getDialect", IDialect.class);
        expected.put("getMigrationContext", MigrationContext.class);

        Set<String> actualNames = new LinkedHashSet<>();
        for (Method method : IMigrationSdk.class.getDeclaredMethods()) {
            actualNames.add(method.getName());
            assertEquals(0, method.getParameterCount(), method.getName());
            assertEquals(expected.get(method.getName()), method.getReturnType(), method.getName());
            assertFalse(java.sql.Connection.class.equals(method.getReturnType()), method.getName());
            assertFalse(javax.sql.DataSource.class.equals(method.getReturnType()), method.getName());
        }
        assertEquals(expected.keySet(), actualNames,
                "the SDK must expose exactly five platform accessors");
    }
}
