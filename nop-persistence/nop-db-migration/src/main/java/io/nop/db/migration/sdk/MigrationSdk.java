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
import io.nop.db.migration.core.MigrationContext;
import io.nop.orm.IOrmTemplate;

import java.util.Objects;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE;

/**
 * Default {@link IMigrationSdk}: a thin facade over one {@link MigrationContext}.
 *
 * <p>It is constructed from the context only; the dialect and the JDBC template are the
 * context's. The facade is read-only in the sense of {@link IMigrationSdk}: it grants access
 * to the context's objects without promising they are immutable.</p>
 */
public class MigrationSdk implements IMigrationSdk {

    private final MigrationContext migrationContext;

    public MigrationSdk(MigrationContext migrationContext) {
        this.migrationContext = Objects.requireNonNull(migrationContext, "migrationContext");
    }

    @Override
    public IJdbcTemplate getJdbcTemplate() {
        return migrationContext.getJdbcTemplate();
    }

    @Override
    public IOrmTemplate getOrmTemplate() {
        IOrmTemplate ormTemplate = migrationContext.getOrmTemplate();
        if (ormTemplate == null) {
            // No ORM runtime was supplied by the entry point: fail loudly instead of
            // returning null or silently rebuilding an ORM against the current database.
            throw new MigrationSdkUnsupportedException(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE,
                    "querySpace=" + migrationContext.getQuerySpace());
        }
        return ormTemplate;
    }

    @Override
    public ITransactionTemplate getTransactionTemplate() {
        return getJdbcTemplate().txn();
    }

    @Override
    public IDialect getDialect() {
        return migrationContext.getDialect();
    }

    @Override
    public MigrationContext getMigrationContext() {
        return migrationContext;
    }
}
