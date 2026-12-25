/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.db.migration.model.DbChangeModel;
import io.nop.orm.model.OrmModel;

import java.util.List;

/**
 * SPI: projects the difference between two ORM models into a list of semantic migration
 * changes ({@link DbChangeModel} domain), so that migration files can be generated from
 * models instead of reverse-engineered rendered SQL.
 *
 * <h2>Contract</h2>
 *
 * <ul>
 * <li><b>Input</b>: the old and the new ORM model (first version supports model-to-model
 * diff only). Dialect context, if any, is supplied by the caller; rendering never happens
 * inside the provider.</li>
 * <li><b>Output</b>: semantic changes only. The supported set is the ten structurally
 * generable change kinds {@code createTable / dropTable / renameColumn / addColumn /
 * dropColumn / alterColumn / createIndex / dropIndex / createView / dropView}. Each change
 * carries logical table/column/index names, the full column definition (type, size,
 * decimal digits, nullable, default, primary-key flag), the querySpace and diff
 * diagnostics (rename pairing evidence, propId-set-changed / suspicious-mass-rename flags
 * passed through, never silently dropped).</li>
 * <li><b>Table rename</b>: never judged automatically. When rename evidence is detected
 * (same structure, different name) the provider fails typed with
 * {@code ERR_DB_MIGRATION_SCHEMA_DIFF_TABLE_RENAME} ({@code UNSUPPORTED_TABLE_RENAME}),
 * listing the old and the new table name; it never produces drop+create.</li>
 * <li><b>Out-of-boundary kinds</b> (foreign key, sequence, standalone unique key): no
 * migration-model element exists, so they are reported as explicit unsupported entries or
 * rejected typed, following {@link SchemaDiffOptions.UnsupportedPolicy}. Never a silent
 * drop and never an {@code sql}/{@code customChange} escape hatch in disguise.</li>
 * <li><b>Aspect filter</b>: {@link SchemaDiffOptions#getAspects()} restricts which aspects
 * of the models are compared (empty set = all aspects). Used by drift checks that compare
 * a recovered database projection limited to recoverable aspects.</li>
 * <li><b>Failure semantics</b>: unloadable input, mismatching querySpaces or an unknown
 * aspect name fail typed ({@code ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID}). The
 * provider must fail typed and must never return an empty result pretending "no
 * difference" — no silent skipping.</li>
 * </ul>
 *
 * <p>The interface and its default implementation live in nop-db-migration; the CLI layer
 * only assembles them.</p>
 */
public interface ISchemaDiffProvider {
    /**
     * Diffs two ORM models and projects the result into semantic migration changes.
     *
     * @param oldModel the baseline model; never {@code null}
     * @param newModel the target model; never {@code null}
     * @param options  diff options (aspect filter, unsupported-change policy)
     * @return the semantic diff result, never {@code null}
     */
    SchemaDiffResult diff(OrmModel oldModel, OrmModel newModel, SchemaDiffOptions options);
}
