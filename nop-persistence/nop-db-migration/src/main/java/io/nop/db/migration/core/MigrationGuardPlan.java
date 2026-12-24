/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.api.GuardKind;

/**
 * The declared guard of one planned change (plan D1/M3): the kind and a human-readable
 * descriptor. The plan <b>never evaluates</b> a guard (it takes no lock, so a result could be
 * stale); it only shows the declaration. {@code NONE} means "there is no guard", which is not
 * the same as an undecidable one.
 */
public final class MigrationGuardPlan {

    private final GuardKind kind;
    private final String descriptor;

    public MigrationGuardPlan(GuardKind kind, String descriptor) {
        this.kind = kind == null ? GuardKind.NONE : kind;
        this.descriptor = descriptor;
    }

    public static MigrationGuardPlan none() {
        return new MigrationGuardPlan(GuardKind.NONE, "NONE");
    }

    public GuardKind getKind() {
        return kind;
    }

    public String getDescriptor() {
        return descriptor;
    }

    /** The fixed JSON shape of D6. */
    public java.util.Map<String, Object> toJsonMap() {
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("kind", kind == null ? null : kind.name());
        map.put("descriptor", descriptor);
        return map;
    }

    @Override
    public String toString() {
        return kind == GuardKind.NONE ? "NONE" : kind + " (" + descriptor + ")";
    }
}
