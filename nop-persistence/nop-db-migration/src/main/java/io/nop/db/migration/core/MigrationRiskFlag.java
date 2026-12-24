/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * The risk flags of one planned change (plan D1/M3). They are derived from the handler
 * declarations and the change model, never from a database read; {@link #NONE} is the explicit
 * "no risk" value so the field is never empty by accident.
 */
public enum MigrationRiskFlag {
    /** The raw {@code sql} escape hatch: the text is opaque and unsafe by definition. */
    UNSAFE_SQL,
    /** A data change with a legacy {@code <where>} text predicate. */
    LEGACY_WHERE,
    /** The change can render more than one statement. */
    MULTI_STATEMENT,
    /** The change can not be replayed automatically. */
    NON_REPLAYABLE,
    /** A human must decide (manual replay class). */
    MANUAL,
    /** The declared inverse loses data. */
    DESTRUCTIVE_INVERSE,
    /** The inverse needs a captured before-image. */
    BEFORE_IMAGE_REQUIRED,
    /** An EQL change: previewable, but not executable in this baseline (WI18). */
    EQL_NOT_EXECUTABLE,
    /** No risk flag applies. */
    NONE
}
