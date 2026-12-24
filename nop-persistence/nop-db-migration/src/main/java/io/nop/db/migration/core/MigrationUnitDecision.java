/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.ErrorCode;

/**
 * The result of the full unit decision of one version key (plan D2):
 * {@code EXECUTE | SKIP(reason) | ERROR(code, detail)}.
 *
 * <p>The decision is a pure function of "history row × migration model × checksum state"
 * (see {@link MigrationUnitDecider}). It contains no write: the caller owns seeding,
 * resetting, attempt allocation and error handling, so the same decision serves the real
 * {@code migrate} unit and every read-only preview.</p>
 */
public final class MigrationUnitDecision {

    /** The three outcome classes of the full function. */
    public enum Kind {
        EXECUTE,
        SKIP,
        ERROR
    }

    private final Kind kind;
    private final MigrationDecisionReason reason;
    private final ErrorCode errorCode;
    private final String detail;

    private MigrationUnitDecision(Kind kind, MigrationDecisionReason reason,
                                  ErrorCode errorCode, String detail) {
        this.kind = kind;
        this.reason = reason;
        this.errorCode = errorCode;
        this.detail = detail;
    }

    public static MigrationUnitDecision execute(MigrationDecisionReason reason) {
        return new MigrationUnitDecision(Kind.EXECUTE, reason, null, null);
    }

    public static MigrationUnitDecision skip(MigrationDecisionReason reason) {
        return new MigrationUnitDecision(Kind.SKIP, reason, null, null);
    }

    public static MigrationUnitDecision error(ErrorCode errorCode, String detail) {
        return new MigrationUnitDecision(Kind.ERROR, null, errorCode, detail);
    }

    public Kind getKind() {
        return kind;
    }

    /** The execute/skip reason; {@code null} for an error. */
    public MigrationDecisionReason getReason() {
        return reason;
    }

    /** The typed error code of an error decision; {@code null} otherwise. */
    public ErrorCode getErrorCode() {
        return errorCode;
    }

    /** The short English detail of an error decision; {@code null} otherwise. */
    public String getDetail() {
        return detail;
    }

    public boolean isExecute() {
        return kind == Kind.EXECUTE;
    }

    public boolean isSkip() {
        return kind == Kind.SKIP;
    }

    public boolean isError() {
        return kind == Kind.ERROR;
    }

    @Override
    public String toString() {
        switch (kind) {
            case EXECUTE:
                return "EXECUTE(" + reason + ")";
            case SKIP:
                return "SKIP(" + reason + ")";
            case ERROR:
            default:
                return "ERROR(" + (errorCode == null ? "?" : errorCode.getErrorCode())
                        + (detail == null ? "" : ": " + detail) + ")";
        }
    }
}
