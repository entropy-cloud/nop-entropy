/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * The typed reasons a successful prefix can not be compensated (plan D4/D5).
 *
 * <p>Every rejection carries one of these tokens plus the change identity and a detail; there
 * is no empty reason and no boolean-only rejection. Reasons are classified as either a
 * <b>policy</b> block (an explicit permission would unblock it), an <b>evidence gap</b> (an
 * external evidence source such as the inverse registry or before-image storage would
 * unblock it) or a <b>hard</b> block (nothing in this work item can unblock it).</p>
 */
public enum CompensabilityReason {

    /** There is no successful prefix row to compensate. */
    NO_SUCCESS_PREFIX,

    /** The target history row is not in a state the compensation may start from. */
    HISTORY_STATE_NOT_COMPENSABLE,

    /** The target history row belongs to a rollback run, not to an apply run. */
    ATTEMPT_KIND_NOT_APPLY,

    /** The migration declares {@code rollback/impossible=true}: always rejected. */
    ROLLBACK_IMPOSSIBLE_DECLARED,

    /** The rollback changeset and the forward changeset do not have the same size. */
    PAIRING_COUNT_MISMATCH,

    /** A paired inverse position is missing, not renderable or of an unsupported type. */
    PAIRING_POSITION_MISSING,

    /** The successful rows are not a contiguous prefix of the changeset positions. */
    SUCCESS_PREFIX_NOT_CONTIGUOUS,

    /** The APPLY attempt contains a change row of another run kind. */
    MIXED_ATTEMPT_ROWS,

    /** A forward change row is still RUNNING: the attempt must be closed first. */
    FORWARD_CHANGE_RUNNING,

    /** No handler is registered for the forward change type. */
    HANDLER_NOT_REGISTERED,

    /** Neither an explicit rollback entry nor an available inverse registry exists. */
    INVERSE_SOURCE_MISSING,

    /** The handler declares an inverse change type but the inverse registry is not available (WI11). */
    INVERSE_REGISTRY_UNAVAILABLE,

    /** A CONDITIONAL change has no usable before-image and no explicit destructive path. */
    BEFORE_IMAGE_REQUIRED,

    /** The before-image lookup failed (storage unavailable / corrupt): a typed failure. */
    BEFORE_IMAGE_UNREADABLE,

    /** A LOSSY / IMPOSSIBLE inverse requires an explicit destructive-rollback permission. */
    DESTRUCTIVE_NOT_ALLOWED,

    /** The failed change may have executed: its guard does not prove it was not applied. */
    FAILED_CHANGE_MAY_HAVE_EXECUTED,

    /** A crashed inverse operation is RUNNING and its guard can not resolve it. */
    CRASHED_INVERSE_UNRESOLVED;

    public boolean isPolicyBlock() {
        return this == DESTRUCTIVE_NOT_ALLOWED;
    }

    public boolean isEvidenceGap() {
        return this == INVERSE_REGISTRY_UNAVAILABLE || this == BEFORE_IMAGE_REQUIRED;
    }

    public boolean isHardBlock() {
        return !isPolicyBlock() && !isEvidenceGap();
    }
}
