/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import org.junit.jupiter.api.Test;

import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ARG_REQUESTED_PROVIDER;
import static io.nop.db.migration.DbMigrationErrors.ARG_RESOLVED_PROVIDER;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * D14: once the lock carrier is resolved it never switches. A later request for another
 * carrier is a typed failure (requested / resolved / querySpace), not a silent ignore.
 */
class TestMigrationLockCarrierFrozen {

    @Test
    void testFrozenGuardTableRejectsResourceLockRequest() {
        MigrationEngine engine = new MigrationEngine();
        engine.init();
        MigrationContext context = new MigrationContext();
        context.setQuerySpace("secondary");
        context.setLockProvider(MigrationLockProvider.RESOURCE_LOCK);

        NopException e = assertThrows(NopException.class, () -> engine.newLockFactory(context));

        assertEquals(ERR_DB_MIGRATION_LOCK_FAILED.getErrorCode(), e.getErrorCode());
        assertEquals("resource-lock", e.getParam(ARG_REQUESTED_PROVIDER));
        assertEquals("guard-table", e.getParam(ARG_RESOLVED_PROVIDER));
        assertEquals("secondary", e.getParam(ARG_QUERY_SPACE));
    }

    @Test
    void testFrozenResourceLockRejectsGuardTableRequest() {
        MigrationEngine engine = new MigrationEngine();
        engine.setResourceLockManager(new RecordingLockManager());
        engine.init();
        MigrationContext context = new MigrationContext();
        context.setLockProvider(MigrationLockProvider.GUARD_TABLE);

        NopException e = assertThrows(NopException.class, () -> engine.newLockFactory(context));

        assertEquals(ERR_DB_MIGRATION_LOCK_FAILED.getErrorCode(), e.getErrorCode());
        assertEquals("guard-table", e.getParam(ARG_REQUESTED_PROVIDER));
        assertEquals("resource-lock", e.getParam(ARG_RESOLVED_PROVIDER));
        assertEquals("default", e.getParam(ARG_QUERY_SPACE));
    }

    @Test
    void testMatchingRequestIsAccepted() {
        MigrationEngine engine = new MigrationEngine();
        engine.init();
        MigrationContext context = new MigrationContext();
        context.setLockProvider(MigrationLockProvider.GUARD_TABLE);

        assertNotNull(engine.newLockFactory(context));
        assertEquals(MigrationLockProvider.GUARD_TABLE, context.getLockProvider());
    }

    @Test
    void testAutoRequestIsNotAConflict() {
        MigrationEngine engine = new MigrationEngine();
        engine.init();
        MigrationContext context = new MigrationContext();
        context.setLockProvider(MigrationLockProvider.AUTO);

        assertNotNull(engine.newLockFactory(context),
                "auto asks for the resolution that already happened; it names no carrier");
        assertEquals(MigrationLockProvider.GUARD_TABLE, context.getLockProvider());
    }

    @Test
    void testBlankQuerySpaceIsReportedAsDefault() {
        MigrationEngine engine = new MigrationEngine();
        engine.init();
        MigrationContext context = new MigrationContext();
        context.setQuerySpace("   ");
        context.setLockProvider(MigrationLockProvider.RESOURCE_LOCK);

        NopException e = assertThrows(NopException.class, () -> engine.newLockFactory(context));
        assertEquals("default", e.getParam(ARG_QUERY_SPACE));
    }

    @Test
    void testRequestBeforeFreezingSelectsTheCarrier() {
        MigrationEngine engine = new MigrationEngine();
        MigrationContext context = new MigrationContext();
        context.setLockManager(new RecordingLockManager());
        context.setLockProvider(MigrationLockProvider.RESOURCE_LOCK);

        assertNotNull(engine.newLockFactory(context));
        assertEquals(MigrationLockProvider.RESOURCE_LOCK, context.getLockProvider());
    }
}
