/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Best-effort existing-schema probe of the takeover guard (plan D6, design 04 §7.3).
 *
 * <p>The platform has no table enumeration API ({@link IJdbcTemplate} only offers
 * {@code existsTable} / {@code getTableMeta}), so a non-empty schema can only be proven
 * through tables the resolved migration files themselves name. The probe is therefore
 * explicitly best effort and its three outcomes are:</p>
 *
 * <ul>
 *   <li>{@link Outcome#EXISTING}: at least one referenced table already exists - an
 *       unmanaged legacy schema is present and {@code migrate} must not silently run on it;</li>
 *   <li>{@link Outcome#CLEAR}: every referenced table is absent;</li>
 *   <li>{@link Outcome#UNPROVABLE}: no resolved migration references a probe-able table
 *       (raw SQL changes, views, an empty migration set, ...): the schema can not be proven
 *       empty, so the caller warns and continues instead of pretending it checked.</li>
 * </ul>
 *
 * <p>It is read-only: it only calls {@code existsTable} and never creates or alters
 * anything.</p>
 */
final class ExistingSchemaProbe {

    enum Outcome {
        /** No probe-able table reference: emptiness can not be proven. */
        UNPROVABLE,
        /** Every referenced table is absent. */
        CLEAR,
        /** At least one referenced table already exists. */
        EXISTING
    }

    private final Outcome outcome;
    private final List<String> referencedTables;
    private final List<String> existingTables;

    private ExistingSchemaProbe(Outcome outcome, List<String> referencedTables,
                                List<String> existingTables) {
        this.outcome = outcome;
        this.referencedTables = Collections.unmodifiableList(new ArrayList<>(referencedTables));
        this.existingTables = Collections.unmodifiableList(new ArrayList<>(existingTables));
    }

    /**
     * Probes every table the resolved migrations reference, in version order, without
     * duplicates.
     */
    static ExistingSchemaProbe probe(IJdbcTemplate jdbcTemplate, String querySpace,
                                     List<DbMigrationModel> migrations) {
        Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
        Set<String> referenced = new TreeSet<>();
        if (migrations != null) {
            for (DbMigrationModel migration : migrations) {
                if (migration == null || migration.getChangeset() == null) {
                    continue;
                }
                for (DbChangeModel change : migration.getChangeset()) {
                    String table = MigrationTableReferences.tableNameOf(change);
                    if (table != null && !table.isEmpty()) {
                        referenced.add(table);
                    }
                }
            }
        }
        List<String> existing = new ArrayList<>();
        for (String table : referenced) {
            if (jdbcTemplate.existsTable(querySpace, table)) {
                existing.add(table);
            }
        }
        Outcome outcome;
        if (referenced.isEmpty()) {
            outcome = Outcome.UNPROVABLE;
        } else if (existing.isEmpty()) {
            outcome = Outcome.CLEAR;
        } else {
            outcome = Outcome.EXISTING;
        }
        return new ExistingSchemaProbe(outcome, new ArrayList<>(referenced), existing);
    }

    Outcome getOutcome() {
        return outcome;
    }

    /** The referenced table names that were probed (empty when nothing could be probed). */
    List<String> getReferencedTables() {
        return referencedTables;
    }

    /** The referenced tables that already exist. */
    List<String> getExistingTables() {
        return existingTables;
    }

    /** Whether the probe had no table to check, so "empty schema" is not proven. */
    boolean isUnprovable() {
        return outcome == Outcome.UNPROVABLE;
    }

    boolean hasExistingTables() {
        return !existingTables.isEmpty();
    }

    @Override
    public String toString() {
        return "ExistingSchemaProbe{" + outcome + ", existing=" + existingTables
                + ", referenced=" + referencedTables + '}';
    }
}
