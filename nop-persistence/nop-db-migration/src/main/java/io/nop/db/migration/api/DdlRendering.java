/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * Where the DDL text of a structural change comes from (D3).
 *
 * <p>This is a ratchet independent of the handler-migration ratchet: a
 * {@link #TRANSITIONAL} entry is still rendered by the migrated legacy
 * construction and records the {@code ddl.xlib} tag that WI15 will deliver.
 * The set of transitional DDL types is pinned by a test and may only shrink.
 * Non-DDL changes are {@link #notApplicable()}.</p>
 */
public final class DdlRendering {
    private static final DdlRendering NOT_APPLICABLE = new DdlRendering(false, false, null);
    private static final DdlRendering DDL_SQL_CREATOR = new DdlRendering(true, false, null);

    private final boolean applicable;
    private final boolean transitional;
    private final String targetTag;

    private DdlRendering(boolean applicable, boolean transitional, String targetTag) {
        this.applicable = applicable;
        this.transitional = transitional;
        this.targetTag = targetTag;
    }

    /**
     * The change is not a structural DDL change (data / sql / customChange /
     * eql / dbTypeFilter).
     */
    public static DdlRendering notApplicable() {
        return NOT_APPLICABLE;
    }

    /**
     * The DDL text comes from a {@code DdlSqlCreator} template entry.
     */
    public static DdlRendering ddlSqlCreator() {
        return DDL_SQL_CREATOR;
    }

    /**
     * The DDL text is still the migrated legacy construction; {@code targetTag}
     * is the {@code ddl.xlib} tag WI15 must deliver before this entry leaves the
     * ratchet.
     */
    public static DdlRendering transitional(String targetTag) {
        if (targetTag == null || targetTag.trim().isEmpty()) {
            throw new IllegalArgumentException("a transitional DDL rendering requires its WI15 target tag");
        }
        return new DdlRendering(true, true, targetTag);
    }

    public boolean isApplicable() {
        return applicable;
    }

    public boolean isTransitional() {
        return transitional;
    }

    public String getTargetTag() {
        return targetTag;
    }

    @Override
    public String toString() {
        if (!applicable) {
            return "NOT_APPLICABLE";
        }
        return transitional ? "TRANSITIONAL(" + targetTag + ")" : "DDL_SQL_CREATOR";
    }
}
