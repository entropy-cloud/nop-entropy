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
 * The decision result for one compensation attempt (plan D3/D4): whether the successful
 * prefix can be compensated, every typed reason that blocks it, and whether executing the
 * plan would perform a destructive inverse operation.
 */
public final class CompensabilityReport {

    private final List<CompensabilityIssue> issues = new ArrayList<>();
    private boolean successPrefix;
    private boolean destructive;
    private InverseResolution inverseResolution;

    /** Whether any successful prefix row exists at all. */
    public boolean hasSuccessPrefix() {
        return successPrefix;
    }

    void setSuccessPrefix(boolean successPrefix) {
        this.successPrefix = successPrefix;
    }

    /** Whether at least one inverse operation is destructive (LOSSY / IMPOSSIBLE). */
    public boolean isDestructive() {
        return destructive;
    }

    void setDestructive(boolean destructive) {
        this.destructive = destructive;
    }

    /** The inverse resolution the decision was based on; reused by the plan and the execution. */
    public InverseResolution getInverseResolution() {
        return inverseResolution;
    }

    void setInverseResolution(InverseResolution inverseResolution) {
        this.inverseResolution = inverseResolution;
    }

    public void addIssue(CompensabilityIssue issue) {
        issues.add(issue);
    }

    public void addIssue(CompensabilityReason reason, String changeId, String detail) {
        addIssue(new CompensabilityIssue(reason, changeId, detail));
    }

    public List<CompensabilityIssue> getIssues() {
        return Collections.unmodifiableList(issues);
    }

    public CompensabilityIssue getFirstIssue() {
        return issues.isEmpty() ? null : issues.get(0);
    }

    public boolean hasIssue(CompensabilityReason reason) {
        for (CompensabilityIssue issue : issues) {
            if (issue.getReason() == reason) {
                return true;
            }
        }
        return false;
    }

    /** Specifically: every blocker is a missing destructive permission. */
    public boolean onlyDestructivePermissionMissing() {
        if (issues.isEmpty()) {
            return false;
        }
        for (CompensabilityIssue issue : issues) {
            if (!issue.getReason().isPolicyBlock()) {
                return false;
            }
        }
        return true;
    }

    /** Specifically: at least one blocker is an external-evidence gap and none is harder. */
    public boolean onlyEvidenceGaps() {
        if (issues.isEmpty()) {
            return false;
        }
        boolean evidence = false;
        for (CompensabilityIssue issue : issues) {
            if (issue.getReason().isHardBlock()) {
                return false;
            }
            evidence |= issue.getReason().isEvidenceGap();
        }
        return evidence;
    }

    public boolean isCompensable() {
        return successPrefix && issues.isEmpty();
    }

    /**
     * A deterministic one-line summary (all reasons, in evaluation order) used as the repair
     * option reason and as the typed error parameter.
     */
    public String summary() {
        if (issues.isEmpty()) {
            return successPrefix
                    ? "the successful prefix is compensable" + (destructive
                    ? " (it contains destructive inverse operations, which must be allowed explicitly)" : "")
                    : "there is no successful prefix to compensate";
        }
        StringBuilder text = new StringBuilder();
        for (CompensabilityIssue issue : issues) {
            if (text.length() > 0) {
                text.append("; ");
            }
            text.append(issue);
        }
        return text.toString();
    }

    @Override
    public String toString() {
        return "CompensabilityReport{prefix=" + successPrefix + ", destructive=" + destructive
                + ", compensable=" + isCompensable() + ", issues=" + issues + '}';
    }
}
