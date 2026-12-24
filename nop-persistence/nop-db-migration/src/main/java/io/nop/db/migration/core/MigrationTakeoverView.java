/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The takeover view of a plan / dry-run document (plan D6): the tables the read-only
 * {@link ExistingSchemaProbe} found without a ledger, whether {@code --allow-existing}
 * was given and whether the probe was unprovable.
 *
 * <p>{@code plan} takes no whole-command lock and samples the schema only through the
 * same read-only probe path the dry-run uses; when the ledger already has rows there is
 * nothing to take over and all fields stay at their neutral values. The view carries no
 * before-image content and no data value.</p>
 */
public final class MigrationTakeoverView {

    private final List<String> existingTables;
    private final boolean allowed;
    private final boolean unprovable;

    public MigrationTakeoverView(List<String> existingTables, boolean allowed, boolean unprovable) {
        this.existingTables = Collections.unmodifiableList(
                new ArrayList<>(existingTables == null ? List.of() : existingTables));
        this.allowed = allowed;
        this.unprovable = unprovable;
    }

    public static MigrationTakeoverView none() {
        return new MigrationTakeoverView(List.of(), false, false);
    }

    public List<String> getExistingTables() {
        return existingTables;
    }

    public boolean isAllowed() {
        return allowed;
    }

    public boolean isUnprovable() {
        return unprovable;
    }

    /** The fixed JSON shape of D6. */
    public java.util.Map<String, Object> toJsonMap() {
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("existingTables", new ArrayList<>(existingTables));
        map.put("allowed", allowed);
        map.put("unprovable", unprovable);
        return map;
    }

    @Override
    public String toString() {
        return "takeover[tables=" + existingTables + ", allowed=" + allowed
                + ", unprovable=" + unprovable + ']';
    }
}
