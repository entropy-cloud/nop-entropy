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
 *
 * <p>A diagnostic produced by the in-lock validate precheck (plan Phase 1b) carries the
 * {@link MigrationProblemCode} it was derived from; a precondition diagnostic has no
 * problem code. A non-blocking ERROR problem is reported as {@code WARN} because the
 * command continues: the problem severity stays in the code, the diagnostic severity says
 * what the command did with it.</p>
 */
public final class MigrationDiagnostic {

    public enum Severity {
        INFO,
        WARN
    }

    private final Severity severity;
    private final MigrationProblemCode code;
    private final String version;
    private final String preconditionId;
    private final String preconditionType;
    private final String message;

    public MigrationDiagnostic(Severity severity, String version, String preconditionId,
                               String preconditionType, String message) {
        this(null, severity, version, preconditionId, preconditionType, message);
    }

    /**
     * A precheck diagnostic: the problem code is the stable identity, the message is the
     * problem message plus its detail.
     */
    public MigrationDiagnostic(MigrationProblemCode code, Severity severity, String version,
                               String message) {
        this(code, severity, version, null, null, message);
    }

    private MigrationDiagnostic(MigrationProblemCode code, Severity severity, String version,
                                String preconditionId, String preconditionType, String message) {
        this.severity = severity;
        this.code = code;
        this.version = version;
        this.preconditionId = preconditionId;
        this.preconditionType = preconditionType;
        this.message = message;
    }

    public Severity getSeverity() {
        return severity;
    }

    /** The validate problem code, or {@code null} for a precondition diagnostic. */
    public MigrationProblemCode getCode() {
        return code;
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

    /** The fixed JSON shape of D6. */
    public java.util.Map<String, Object> toJsonMap() {
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("severity", severity.name());
        map.put("code", code == null ? null : code.name());
        map.put("version", version);
        map.put("message", message);
        return map;
    }

    @Override
    public String toString() {
        return "MigrationDiagnostic{" + severity + (code == null ? "" : ", code=" + code)
                + ", version=" + version
                + ", preconditionId=" + preconditionId + ", type=" + preconditionType
                + ", message=" + message + '}';
    }
}
