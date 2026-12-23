/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * One structured diagnostic of a migration command (D3): the severity plus the
 * precondition identity and message that produced it.
 *
 * <p>It is the testable signal of {@code CONTINUE} ({@code INFO}) and {@code WARN}
 * ({@code WARN}) precondition actions - callers assert the list, not the log text.</p>
 */
public final class MigrationDiagnostic {

    public enum Severity {
        INFO,
        WARN
    }

    private final Severity severity;
    private final String version;
    private final String preconditionId;
    private final String preconditionType;
    private final String message;

    public MigrationDiagnostic(Severity severity, String version, String preconditionId,
                               String preconditionType, String message) {
        this.severity = severity;
        this.version = version;
        this.preconditionId = preconditionId;
        this.preconditionType = preconditionType;
        this.message = message;
    }

    public Severity getSeverity() {
        return severity;
    }

    public String getVersion() {
        return version;
    }

    public String getPreconditionId() {
        return preconditionId;
    }

    public String getPreconditionType() {
        return preconditionType;
    }

    public String getMessage() {
        return message;
    }

    @Override
    public String toString() {
        return "MigrationDiagnostic{" + severity + ", version=" + version
                + ", preconditionId=" + preconditionId + ", type=" + preconditionType
                + ", message=" + message + '}';
    }
}
