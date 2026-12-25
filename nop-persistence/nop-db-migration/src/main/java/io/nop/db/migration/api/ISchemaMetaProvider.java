/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import java.util.List;

/**
 * SPI: recovers schema metadata (nullable/default/precision/scale/comment/PK membership,
 * indexes, views, foreign keys) from a live database for diagnostics output, explicit
 * {@code rollback} and {@code repair --compensate} metadata completion.
 *
 * <h2>Contract</h2>
 *
 * <ul>
 * <li><b>Role boundary</b>: this provider only feeds diagnostics, explicit rollback and
 * repair compensation. It never changes automatic state transitions or automatic
 * compensation decisions.</li>
 * <li><b>Three-value semantics</b>: every answer is
 * {@code available / not-available / unknown} via {@link MetaValue}. Missing metadata is
 * never silently treated as "none". A broken provider or invalid coordinates is a typed
 * failure ({@code ERR_DB_MIGRATION_SCHEMA_META_LOOKUP_FAILED}), never a quiet empty
 * result — no silent skipping.</li>
 * <li><b>Probe channel</b>: implementations probe through the platform JDBC template /
 * dataset-meta and dialect facilities; raw JDBC is not used.</li>
 * <li><b>First-version allowance</b>: methods not consumed by any closed loop may be
 * implemented as {@code NOT_AVAILABLE} constants with an explicit javadoc declaration in
 * the implementation. The three-value semantics keep this visible, not silent.</li>
 * </ul>
 *
 * <p>The interface is defined in nop-db-migration; the first-version implementation
 * recovers metadata via H2 {@code information_schema}; CLI/startup production wiring is
 * deferred until a real consumer exists.</p>
 */
public interface ISchemaMetaProvider {
    /**
     * @return the table's presence and identity in the querySpace; {@code AVAILABLE}
     * means the table exists.
     */
    MetaValue<SchemaTableMeta> getTableMeta(String querySpace, String tableName);

    /**
     * @return the recoverable per-column aspects (type, precision, scale, nullable,
     * default, comment, PK membership) of all columns of the table.
     */
    MetaValue<List<SchemaColumnMeta>> getColumnMetas(String querySpace, String tableName);

    /**
     * @return the recoverable index set (uniqueness, column order, method) of the table.
     */
    MetaValue<List<SchemaIndexMeta>> getIndexMetas(String querySpace, String tableName);

    /**
     * Not consumed by any closed loop in the first version; implementations may return
     * {@code NOT_AVAILABLE} with an explicit javadoc declaration.
     *
     * @return the foreign keys of the table.
     */
    MetaValue<List<SchemaForeignKeyMeta>> getForeignKeyMetas(String querySpace, String tableName);

    /**
     * Not consumed by any closed loop in the first version; implementations may return
     * {@code NOT_AVAILABLE} with an explicit javadoc declaration.
     *
     * @return the view definition when the dialect exposes it.
     */
    MetaValue<String> getViewDefinition(String querySpace, String viewName);

    /**
     * Not consumed by any closed loop in the first version; implementations may return
     * {@code NOT_AVAILABLE} with an explicit javadoc declaration.
     *
     * @return the sequence names visible in the querySpace.
     */
    MetaValue<List<String>> getSequenceNames(String querySpace);
}
