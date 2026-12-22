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
        // The migration context of this baseline carries no ORM template. An ORM-backed
        // entry point must supply one through the context in a later work item; until then
        // the SDK fails loudly instead of returning null.
        throw new MigrationSdkUnsupportedException(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE,
                "querySpace=" + migrationContext.getQuerySpace());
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
