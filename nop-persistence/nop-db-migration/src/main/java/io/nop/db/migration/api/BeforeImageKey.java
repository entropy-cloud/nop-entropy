/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import java.util.Objects;

/**
 * Identity of one before-image lookup: the ledger identity of the <b>forward</b> change
 * (plan D10).
 *
 * <p>The key names the version, the forward apply attempt and the change id. It deliberately
 * carries no change content and no database reference: the before-image can only come from
 * what was captured when the change was applied, never from a query against the current
 * database.</p>
 */
public final class BeforeImageKey {

    private final String version;
    private final int applyAttempt;
    private final String changeId;

    public BeforeImageKey(String version, int applyAttempt, String changeId) {
        this.version = Objects.requireNonNull(version, "version");
        this.applyAttempt = applyAttempt;
        this.changeId = Objects.requireNonNull(changeId, "changeId");
    }

    public String getVersion() {
        return version;
    }

    /** The forward APPLY attempt that executed the change. */
    public int getApplyAttempt() {
        return applyAttempt;
    }

    public String getChangeId() {
        return changeId;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof BeforeImageKey)) {
            return false;
        }
        BeforeImageKey other = (BeforeImageKey) o;
        return applyAttempt == other.applyAttempt
                && version.equals(other.version)
                && changeId.equals(other.changeId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(version, applyAttempt, changeId);
    }

    @Override
    public String toString() {
        return "BeforeImageKey{version=" + version + ", applyAttempt=" + applyAttempt
                + ", changeId=" + changeId + '}';
    }
}
