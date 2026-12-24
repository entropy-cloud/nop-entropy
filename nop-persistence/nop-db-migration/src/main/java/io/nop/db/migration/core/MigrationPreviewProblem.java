/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * A typed failure of the on-demand SQL preview (plan D3): a change of an executable
 * migration could not be rendered. The migration stops after it, the other migrations keep
 * rendering, and the command exits non-zero.
 *
 * <p>The problem carries the error code and message of the original {@code NopException};
 * the full SQL text is never copied into it.</p>
 */
public final class MigrationPreviewProblem {

    private final String version;
    private final String changeId;
    private final String errorCode;
    private final String errorMessage;

    public MigrationPreviewProblem(String version, String changeId, String errorCode,
                                   String errorMessage) {
        this.version = version;
        this.changeId = changeId;
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
    }

    public String getVersion() {
        return version;
    }

    public String getChangeId() {
        return changeId;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public String toText() {
        return "render failed: version=" + version
                + " changeId=" + changeId
                + " error=" + errorCode
                + (errorMessage == null ? "" : ": " + errorMessage);
    }

    @Override
    public String toString() {
        return toText();
    }
}
