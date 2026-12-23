/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.commons.util.StringHelper;

import java.util.Objects;

/**
 * One aspect entry of the captured structure section (plan D4).
 *
 * <p>Every aspect is explicit: either {@link Status#CAPTURED} with its lossless textual
 * value, or {@link Status#UNAVAILABLE} with a typed reason and the source that would be
 * required. An absent entry is a format error, never "not captured silently".</p>
 */
public final class BeforeImageAspect {

    public enum Status {
        CAPTURED,
        UNAVAILABLE
    }

    private final String name;
    private final Status status;
    private final String value;
    private final String reason;
    private final String requiredSource;

    private BeforeImageAspect(String name, Status status, String value, String reason,
                              String requiredSource) {
        this.name = Objects.requireNonNull(name, "name");
        this.status = Objects.requireNonNull(status, "status");
        this.value = value;
        this.reason = reason;
        this.requiredSource = requiredSource;
    }

    public static BeforeImageAspect captured(String name, String value) {
        return new BeforeImageAspect(name, Status.CAPTURED, value, null, null);
    }

    public static BeforeImageAspect unavailable(String name, String reason, String requiredSource) {
        if (StringHelper.isBlank(reason)) {
            throw new IllegalArgumentException("an unavailable aspect needs a typed reason");
        }
        return new BeforeImageAspect(name, Status.UNAVAILABLE, null, reason, requiredSource);
    }

    public String getName() {
        return name;
    }

    public Status getStatus() {
        return status;
    }

    public String getValue() {
        return value;
    }

    public String getReason() {
        return reason;
    }

    public String getRequiredSource() {
        return requiredSource;
    }

    @Override
    public String toString() {
        // the value is metadata (types/names), never row content; still keep the output short
        return "BeforeImageAspect{" + name + "=" + status
                + (requiredSource == null ? "" : ", requiredSource=" + requiredSource) + '}';
    }
}
