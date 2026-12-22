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

/**
 * Read-only facade of the migration runtime for extension points such as {@code customChange}.
 *
 * <p>The facade only exposes platform abstractions: no {@code Connection}, {@code DataSource}
 * or other raw JDBC object is reachable from it. "Read-only" describes the interface surface
 * (it declares no mutating operation); it does not promise that the returned objects are
 * immutable - {@link MigrationContext}, for example, has setters and is returned as is.</p>
 */
public interface IMigrationSdk {

    IJdbcTemplate getJdbcTemplate();

    /**
     * The ORM template of the migration runtime.
     *
     * @throws MigrationSdkUnsupportedException when the runtime has no ORM template; the
     *         carried error code is
     *         {@code nop.err.db-migration.sdk-orm-template-unavailable}. The SDK never
     *         returns null for it.
     */
    IOrmTemplate getOrmTemplate();

    ITransactionTemplate getTransactionTemplate();

    IDialect getDialect();

    MigrationContext getMigrationContext();
}
