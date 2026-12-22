/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.commons.util.StringHelper;

/**
 * The three-valued answer of a before-image lookup (plan D10, design 02 §七).
 *
 * <p>It is one of:</p>
 * <ul>
 *   <li>{@link Status#CAPTURED}: an image was captured at apply time; {@link #getCaptured()}
 *       says which declaration it satisfies ({@code STRUCTURE} / {@code DATA} /
 *       {@code STRUCTURE_AND_DATA});</li>
 *   <li>{@link Status#NOT_CAPTURED}: nothing was captured for this change; the reason is a
 *       typed explanation, never a silent "not needed";</li>
 *   <li>{@link Status#UNREADABLE}: an image may exist but can not be read (storage
 *       unavailable, corrupt). It is a typed failure, never treated as absent or as present.</li>
 * </ul>
 *
 * <p>The value carries no image content: the compensator consumes only presence and kind, so
 * content can never leak into a log, an error message or a metric. The content itself stays in
 * the before-image store owned by WI11.</p>
 */
public final class BeforeImage {

    public enum Status {
        CAPTURED,
        NOT_CAPTURED,
        UNREADABLE
    }

    private final Status status;
    private final BeforeImageRequirement captured;
    private final String reason;

    private BeforeImage(Status status, BeforeImageRequirement captured, String reason) {
        this.status = status;
        this.captured = captured;
        this.reason = reason;
    }

    public static BeforeImage captured(BeforeImageRequirement captured) {
        if (captured == null || captured == BeforeImageRequirement.NONE) {
            throw new IllegalArgumentException("a captured before-image must declare STRUCTURE, DATA "
                    + "or STRUCTURE_AND_DATA");
        }
        return new BeforeImage(Status.CAPTURED, captured, null);
    }

    public static BeforeImage notCaptured(String reason) {
        if (StringHelper.isBlank(reason)) {
            throw new IllegalArgumentException("a missing before-image needs a typed reason");
        }
        return new BeforeImage(Status.NOT_CAPTURED, null, reason);
    }

    public static BeforeImage unreadable(String reason) {
        if (StringHelper.isBlank(reason)) {
            throw new IllegalArgumentException("an unreadable before-image needs a typed reason");
        }
        return new BeforeImage(Status.UNREADABLE, null, reason);
    }

    public Status getStatus() {
        return status;
    }

    /** What was captured; only non-null for {@link Status#CAPTURED}. */
    public BeforeImageRequirement getCaptured() {
        return captured;
    }

    /** The typed reason of a missing or unreadable image; never image content. */
    public String getReason() {
        return reason;
    }

    /**
     * Whether this answer satisfies the requirement of a change: a captured image must cover
     * every declared aspect (a STRUCTURE-only image does not satisfy STRUCTURE_AND_DATA).
     */
    public boolean satisfies(BeforeImageRequirement required) {
        if (required == null || required == BeforeImageRequirement.NONE) {
            return true;
        }
        if (status != Status.CAPTURED || captured == null) {
            return false;
        }
        if (captured == BeforeImageRequirement.STRUCTURE_AND_DATA) {
            return true;
        }
        return captured == required;
    }

    @Override
    public String toString() {
        return "BeforeImage{" + status + (captured == null ? "" : ", captured=" + captured)
                + (reason == null ? "" : ", reason=" + reason) + '}';
    }
}
