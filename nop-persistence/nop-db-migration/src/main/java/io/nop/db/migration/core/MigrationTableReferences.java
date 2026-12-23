/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DeleteDataChange;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropIndexChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.model.UpdateDataChange;

/**
 * The table names a change refers to (plan D6): the existing-schema probe can only prove a
 * non-empty schema through tables a migration itself names. Views are not tables and are
 * deliberately not probed.
 *
 * <p>This is a best-effort reference extraction, not a schema model: a raw SQL change
 * contributes nothing.</p>
 */
final class MigrationTableReferences {

    private MigrationTableReferences() {
    }

    /** The referenced table name of one change, or {@code null}. */
    static String tableNameOf(DbChangeModel change) {
        if (change instanceof CreateTableChange) {
            return ((CreateTableChange) change).getName();
        }
        if (change instanceof DropTableChange) {
            return ((DropTableChange) change).getName();
        }
        if (change instanceof AddColumnChange) {
            return ((AddColumnChange) change).getTableName();
        }
        if (change instanceof DropColumnChange) {
            return ((DropColumnChange) change).getTableName();
        }
        if (change instanceof AlterColumnChange) {
            return ((AlterColumnChange) change).getTableName();
        }
        if (change instanceof RenameColumnChange) {
            return ((RenameColumnChange) change).getTableName();
        }
        if (change instanceof CreateIndexChange) {
            return ((CreateIndexChange) change).getTableName();
        }
        if (change instanceof DropIndexChange) {
            return ((DropIndexChange) change).getTableName();
        }
        if (change instanceof InsertDataChange) {
            return ((InsertDataChange) change).getTableName();
        }
        if (change instanceof UpdateDataChange) {
            return ((UpdateDataChange) change).getTableName();
        }
        if (change instanceof DeleteDataChange) {
            return ((DeleteDataChange) change).getTableName();
        }
        if (change instanceof RenameTableChange) {
            // the renamed table exists under its old name until the migration runs
            return ((RenameTableChange) change).getOldTableName();
        }
        return null;
    }
}
