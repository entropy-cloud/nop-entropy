/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.util.StringHelper;

import java.util.Objects;

/**
 * One typed reason why a successful prefix (or one of its changes) is not compensable
 * (plan D4). The change id is the forward change when known; the detail never contains
 * before-image content or data values.
 */
public final class CompensabilityIssue {

    private final CompensabilityReason reason;
    private final String changeId;
    private final String detail;

    public CompensabilityIssue(CompensabilityReason reason, String changeId, String detail) {
        this.reason = Objects.requireNonNull(reason, "reason");
        if (StringHelper.isBlank(detail)) {
            throw new IllegalArgumentException("a compensability issue needs a non-empty detail: " + reason);
        }
        this.changeId = changeId;
        this.detail = detail;
    }

    public CompensabilityReason getReason() {
        return reason;
    }

    public String getChangeId() {
        return changeId;
    }

    public String getDetail() {
        return detail;
    }

    @Override
    public String toString() {
        return reason + (changeId == null ? "" : "[" + changeId + "]") + ": " + detail;
    }
}
