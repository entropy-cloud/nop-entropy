/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.model.DbChangeModel;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_REPLAY_CLASS;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_RUN_ON_ALWAYS_NOT_REPLAYABLE;

/**
 * Plan-time consumer of the per-change replay classification (D6/R4).
 *
 * <p>A migration declared {@code runOn=ALWAYS} is meant to be re-executed on
 * every command. That is only sound for changes that can be replayed:
 * {@code GUARDED} and {@code REPLAY_SAFE} always, {@code TRANSACTIONAL_ONLY}
 * only when the dialect can roll back DDL in a transaction. {@code MANUAL} and
 * {@code NON_REPLAYABLE} changes are rejected on every dialect.</p>
 *
 * <p>The classification is derived by the handler, never read from the user
 * migration model. The rejection happens before an attempt is allocated and
 * before any change row is written. Runtime re-execution of an already applied
 * version is out of scope: the applied branch still returns early.</p>
 */
public final class MigrationReplayPlanner {
    private MigrationReplayPlanner() {
    }

    /**
     * The rejection predicate of {@code runOn=ALWAYS}: exactly the five
     * adjudicated rows of the truth table.
     */
    public static boolean rejects(ReplayClass replayClass, boolean ddlTransactionSupported) {
        if (replayClass == null) {
            throw new NopException(ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION)
                    .param(ARG_CHANGE_TYPE, null)
                    .param(ARG_DETAIL, "replayClass is null (there is no optimistic default)");
        }
        switch (replayClass) {
            case NON_REPLAYABLE:
            case MANUAL:
                return true;
            case TRANSACTIONAL_ONLY:
                return !ddlTransactionSupported;
            case GUARDED:
            case REPLAY_SAFE:
                return false;
            default:
                throw new NopException(ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION)
                        .param(ARG_CHANGE_TYPE, null)
                        .param(ARG_DETAIL, "unclassified replayClass: " + replayClass);
        }
    }

    /**
     * Requires one change of an {@code ALWAYS} migration to be replayable.
     */
    public static void requireReplayable(String version, DbChangeModel change,
                                         IMigrationChangeHandler handler,
                                         boolean ddlTransactionSupported) {
        ReplayClass replayClass = handler.getDeclarations().getReplayClass();
        if (!rejects(replayClass, ddlTransactionSupported)) {
            return;
        }
        throw new NopException(ERR_DB_MIGRATION_RUN_ON_ALWAYS_NOT_REPLAYABLE)
                .param(ARG_VERSION, version)
                .param(ARG_CHANGE_ID, change.getId())
                .param(ARG_CHANGE_TYPE, change.getType())
                .param(ARG_REPLAY_CLASS, replayClass.name())
                .param(ARG_DETAIL, ddlTransactionSupported);
    }
}
