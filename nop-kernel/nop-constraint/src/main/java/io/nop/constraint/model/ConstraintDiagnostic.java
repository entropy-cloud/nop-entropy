/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Typed diagnostic of a constraint evaluation: stable code, i18n message key, unlocalized params,
 * severity, runtime data path, optional source reference, ids, causes and disposition.
 *
 * <p>{@code causes} carries branch failures of {@code AnyOf}/{@code ExactlyOne}/{@code Not}/{@code Cases};
 * {@code disposition} is the post-evaluation governance axis, not a truth value.
 * See {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 5.3.</p>
 */
public final class ConstraintDiagnostic {

    private final String code;
    private final String messageKey;
    private final Map<String, Object> params;
    private final ConstraintSeverity severity;
    private final DataPath dataPath;
    private final SourceRef source;
    private final String constraintId;
    private final String obligationId;
    private final List<ConstraintDiagnostic> causes;
    private final Disposition disposition;

    ConstraintDiagnostic(String code, String messageKey, Map<String, Object> params,
                         ConstraintSeverity severity, DataPath dataPath, SourceRef source,
                         String constraintId, String obligationId,
                         List<ConstraintDiagnostic> causes, Disposition disposition) {
        this.code = Guard.notNull(code, "code");
        this.messageKey = Guard.notNull(messageKey, "messageKey");
        this.params = params == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(params));
        this.severity = Guard.notNull(severity, "severity");
        this.dataPath = Guard.notNull(dataPath, "dataPath");
        this.source = source;
        this.constraintId = constraintId;
        this.obligationId = obligationId;
        this.causes = causes == null ? List.of() : List.copyOf(causes);
        this.disposition = Guard.notNull(disposition, "disposition");
    }

    static ConstraintDiagnostic of(String code, String messageKey, Map<String, Object> params,
                                   ConstraintSeverity severity, DataPath dataPath, SourceRef source,
                                   String constraintId, String obligationId,
                                   List<ConstraintDiagnostic> causes, Disposition disposition) {
        return new ConstraintDiagnostic(code, messageKey, params, severity, dataPath, source,
                constraintId, obligationId, causes, disposition);
    }

    public String code() {
        return code;
    }

    public String messageKey() {
        return messageKey;
    }

    public Map<String, Object> params() {
        return params;
    }

    public ConstraintSeverity severity() {
        return severity;
    }

    public DataPath dataPath() {
        return dataPath;
    }

    public SourceRef source() {
        return source;
    }

    public String constraintId() {
        return constraintId;
    }

    public String obligationId() {
        return obligationId;
    }

    public List<ConstraintDiagnostic> causes() {
        return causes;
    }

    public Disposition disposition() {
        return disposition;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof ConstraintDiagnostic))
            return false;
        ConstraintDiagnostic other = (ConstraintDiagnostic) o;
        return code.equals(other.code) && messageKey.equals(other.messageKey) && params.equals(other.params)
                && severity == other.severity && dataPath.equals(other.dataPath)
                && Objects.equals(source, other.source) && Objects.equals(constraintId, other.constraintId)
                && Objects.equals(obligationId, other.obligationId) && causes.equals(other.causes)
                && disposition == other.disposition;
    }

    @Override
    public int hashCode() {
        return Objects.hash(code, messageKey, params, severity, dataPath, source, constraintId,
                obligationId, causes, disposition);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("ConstraintDiagnostic[code=");
        sb.append(code).append(", severity=").append(severity).append(", dataPath=").append(dataPath)
                .append(", disposition=").append(disposition).append(", causes=").append(causes.size())
                .append(']');
        return sb.toString();
    }
}
