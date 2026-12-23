/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * The target selection of a rollback command (plan D8).
 *
 * <p>Exactly one selector is carried. {@code last} and {@code count} select the newest
 * <em>applied</em> history rows, {@code to} rolls back every applied row strictly above the
 * given version (the version itself stays untouched), and {@code version} is the legacy
 * single-version entry that is kept as a compatible alias: its selection is exactly
 * {@code {V}} and {@code V} must be the latest applied version (or a resumable rollback
 * attempt of {@code V}).</p>
 *
 * <p>The shape of the selection (exactly one selector, {@code count >= 1}) is a CLI usage
 * concern; this type only refuses to represent an impossible value.</p>
 */
public final class RollbackSelection {

    public enum Kind {
        /** Legacy {@code --version V}: exactly {@code V}, which must be the latest applied. */
        VERSION,
        /** {@code --to V}: every applied version strictly greater than {@code V}. */
        TO,
        /** {@code --count N}: the newest {@code N} applied versions. */
        COUNT,
        /** {@code --last}: the newest applied version. */
        LAST
    }

    private final Kind kind;
    private final String version;
    private final int count;

    private RollbackSelection(Kind kind, String version, int count) {
        this.kind = kind;
        this.version = version;
        this.count = count;
    }

    public static RollbackSelection version(String version) {
        return new RollbackSelection(Kind.VERSION, version, 0);
    }

    public static RollbackSelection to(String version) {
        return new RollbackSelection(Kind.TO, version, 0);
    }

    public static RollbackSelection count(int count) {
        return new RollbackSelection(Kind.COUNT, null, count);
    }

    public static RollbackSelection last() {
        return new RollbackSelection(Kind.LAST, null, 0);
    }

    public Kind getKind() {
        return kind;
    }

    /** The version of a {@code VERSION} or {@code TO} selection, otherwise {@code null}. */
    public String getVersion() {
        return version;
    }

    /** The count of a {@code COUNT} selection, otherwise {@code 0}. */
    public int getCount() {
        return count;
    }

    @Override
    public String toString() {
        switch (kind) {
            case VERSION:
                return "--version " + version;
            case TO:
                return "--to " + version;
            case COUNT:
                return "--count " + count;
            case LAST:
            default:
                return "--last";
        }
    }
}
