/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.nop;

import io.nop.constraint.model.ConstraintDiagnostic;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.ConstraintSeverity;
import io.nop.constraint.model.Disposition;
import io.nop.constraint.model.SourceRef;
import io.nop.api.core.beans.ErrorBean;
import io.nop.api.core.util.SourceLocation;
import io.nop.api.core.validate.IValidationErrorCollector;
import io.nop.core.exceptions.ErrorMessageManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Maps {@link ConstraintResult} / {@link ConstraintDiagnostic} to Nop {@link ErrorBean}s (design
 * {@code ai-dev/design/nop-constraint/04-runtime-and-integration.md} sections 3.2 and 3.3).
 *
 * <p>Mapping contract:</p>
 * <ul>
 * <li>{@code code} to {@code errorCode}; {@code messageKey} to {@code description}, resolved
 * explicitly through {@code ErrorMessageManager.getErrorDescription(locale, messageKey, params)} —
 * never through {@code resolveErrorBean}'s errorCode lookup. When no message exists the
 * {@code messageKey} itself is used as the template with {@code params} interpolation; the code's
 * translation is never substituted.</li>
 * <li>{@code params} gain {@code dataPath}/{@code constraintId}/{@code obligationId}/
 * {@code sourcePath}/{@code line}/{@code attr}; {@code severity} maps to the int scale
 * (ERROR=100 / WARN=50 / INFO=10); {@code source} maps to {@code ErrorBean.loc(SourceLocation)};
 * {@code causes} map to {@code details} recursively.</li>
 * <li>{@code errorStatus}/{@code bizFatal}/{@code forPublic} stay unset; {@code disposition} does
 * not enter the bean and {@code WAIVED}/{@code NOT_REGISTERED} diagnostics are excluded from the
 * effective diagnostics sent to collectors.</li>
 * <li>After i18n resolution the bean and its recursive details are marked
 * {@code setResolved(true)} <em>before</em> {@code collector.addError}, so
 * {@code DefaultValidationErrorCollector} does not re-translate the description by errorCode.</li>
 * </ul>
 */
public final class ConstraintErrorBeanMapper {

    /**
     * Int severity of {@code ConstraintSeverity.ERROR}; the default {@code fatalSeverity} of the
     * adapter contract.
     */
    public static final int SEVERITY_ERROR = 100;

    /**
     * Int severity of {@code ConstraintSeverity.WARN}: collected, not fatal.
     */
    public static final int SEVERITY_WARN = 50;

    /**
     * Int severity of {@code ConstraintSeverity.INFO}.
     */
    public static final int SEVERITY_INFO = 10;

    private ConstraintErrorBeanMapper() {
    }

    /**
     * Maps a {@link ConstraintSeverity} to the Nop int scale where higher means more severe.
     */
    public static int severityInt(ConstraintSeverity severity) {
        switch (severity) {
            case ERROR:
                return SEVERITY_ERROR;
            case WARN:
                return SEVERITY_WARN;
            case INFO:
                return SEVERITY_INFO;
            default:
                throw new IllegalArgumentException("Unknown constraint severity: " + severity);
        }
    }

    /**
     * The effective diagnostics of a result: {@code WAIVED} and {@code NOT_REGISTERED} are
     * governance dispositions, not violations, and never reach a collector.
     */
    public static List<ConstraintDiagnostic> effectiveDiagnostics(List<ConstraintDiagnostic> diagnostics) {
        List<ConstraintDiagnostic> effective = new ArrayList<>(diagnostics.size());
        for (ConstraintDiagnostic diagnostic : diagnostics) {
            Disposition disposition = diagnostic.disposition();
            if (disposition == Disposition.WAIVED || disposition == Disposition.NOT_REGISTERED)
                continue;
            effective.add(diagnostic);
        }
        return effective;
    }

    /**
     * Maps the effective diagnostics of a result to {@link ErrorBean}s. The caller supplies the
     * locale ({@code null} lets {@code ErrorMessageManager} apply its default locale).
     */
    public static List<ErrorBean> toErrorBeans(List<ConstraintDiagnostic> diagnostics, String locale) {
        List<ErrorBean> beans = new ArrayList<>();
        for (ConstraintDiagnostic diagnostic : effectiveDiagnostics(diagnostics)) {
            beans.add(toErrorBean(diagnostic, locale));
        }
        return beans;
    }

    /**
     * Convenience overload mapping the effective diagnostics of a {@link ConstraintResult}.
     */
    public static List<ErrorBean> toErrorBeans(ConstraintResult result, String locale) {
        return toErrorBeans(result.diagnostics(), locale);
    }

    /**
     * Feeds the effective diagnostics of a result to {@code collector.addError}, one bean at a
     * time. Exceptions thrown by the collector (fatal severity, {@code THROW_ERROR}, caller
     * behavior) propagate unswallowed.
     */
    public static void toCollector(List<ConstraintDiagnostic> diagnostics, String locale,
                                   IValidationErrorCollector collector) {
        for (ConstraintDiagnostic diagnostic : effectiveDiagnostics(diagnostics)) {
            collector.addError(toErrorBean(diagnostic, locale));
        }
    }

    /**
     * Convenience overload feeding the effective diagnostics of a {@link ConstraintResult} to the
     * collector.
     */
    public static void toCollector(ConstraintResult result, String locale,
                                   IValidationErrorCollector collector) {
        toCollector(result.diagnostics(), locale, collector);
    }

    /**
     * Maps a single diagnostic per the design 04 section 3.2 table. The returned bean is fully
     * resolved ({@code isResolved() == true}, recursively over details).
     */
    public static ErrorBean toErrorBean(ConstraintDiagnostic diagnostic, String locale) {
        Map<String, Object> params = new LinkedHashMap<>(diagnostic.params());
        params.put("dataPath", diagnostic.dataPath().value());
        if (diagnostic.constraintId() != null)
            params.put("constraintId", diagnostic.constraintId());
        if (diagnostic.obligationId() != null)
            params.put("obligationId", diagnostic.obligationId());
        SourceRef source = diagnostic.source();
        if (source != null) {
            params.put("sourcePath", source.sourcePath());
            params.put("line", source.line());
            if (source.attr() != null)
                params.put("attr", source.attr());
        }

        ErrorBean bean = new ErrorBean();
        bean.setErrorCode(diagnostic.code());
        bean.setSeverity(severityInt(diagnostic.severity()));
        bean.setParams(params);

        // Explicit messageKey resolution (not resolveErrorBean's errorCode lookup); when no
        // message is registered the messageKey itself is the template fallback.
        String description = ErrorMessageManager.instance()
                .getErrorDescription(locale, diagnostic.messageKey(), params);
        if (description == null)
            description = ErrorMessageManager.instance()
                    .resolveDescription(locale, diagnostic.messageKey(), params);
        bean.setDescription(description);

        if (source != null && !source.sourcePath().isEmpty())
            bean.loc(SourceLocation.fromLine(source.sourcePath(), source.line(), source.col()));

        if (!diagnostic.causes().isEmpty()) {
            Map<String, ErrorBean> details = new LinkedHashMap<>();
            for (int i = 0; i < diagnostic.causes().size(); i++) {
                ErrorBean causeBean = toErrorBean(diagnostic.causes().get(i), locale);
                String key = causeBean.getErrorCode();
                if (details.containsKey(key))
                    key = key + "." + i;
                details.put(key, causeBean);
            }
            bean.setDetails(details);
        }

        markResolved(bean);
        return bean;
    }

    /**
     * Marks the bean and its recursive details as resolved so a
     * {@code DefaultValidationErrorCollector} cannot overwrite the messageKey-derived description
     * through the errorCode lookup.
     */
    private static void markResolved(ErrorBean bean) {
        bean.setResolved(true);
        if (bean.getDetails() != null) {
            for (ErrorBean detail : bean.getDetails().values()) {
                markResolved(detail);
            }
        }
    }
}
