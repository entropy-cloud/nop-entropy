/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.nop;

import io.nop.api.core.beans.ErrorBean;
import io.nop.api.core.validate.IValidationErrorCollector;
import io.nop.api.core.validate.ListValidationErrorCollector;
import io.nop.constraint.model.ConstraintModels;
import io.nop.constraint.model.ConstraintSeverity;
import io.nop.constraint.model.DataPath;
import io.nop.constraint.model.Disposition;
import io.nop.constraint.model.SourceRef;
import io.nop.core.exceptions.ErrorMessageManager;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.i18n.I18nMessageManager;
import io.nop.core.model.validator.DefaultValidationErrorCollector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ErrorBean mapping table (design
 * {@code ai-dev/design/nop-constraint/04-runtime-and-integration.md} sections 3.2/3.4): severity
 * ints, per-field mapping with sourceLocation/details/dataPath, the three hard i18n semantics
 * (messageKey resolution with code != messageKey, template fallback, re-translation protection),
 * and exclusion of WAIVED/NOT_REGISTERED dispositions from the effective diagnostics.
 */
public class TestConstraintErrorBeanMapper {

    private static final String CODE = "TEST_I18N_CODE";
    private static final String MESSAGE_KEY = "nop.err.constraint.test.code-msg";
    private static final String MESSAGE_KEY_TEXT = "Test message from the message key";
    private static final String CODE_TEXT = "Code translation that must not be used";

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
        Map<String, String> messages = new HashMap<>();
        messages.put(MESSAGE_KEY, MESSAGE_KEY_TEXT);
        messages.put(CODE, CODE_TEXT);
        I18nMessageManager.instance().registerMessages("en", messages);
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    @Test
    public void testSeverityIntMapping() {
        assertEquals(100, ConstraintErrorBeanMapper.severityInt(ConstraintSeverity.ERROR));
        assertEquals(50, ConstraintErrorBeanMapper.severityInt(ConstraintSeverity.WARN));
        assertEquals(10, ConstraintErrorBeanMapper.severityInt(ConstraintSeverity.INFO));
        assertEquals(ConstraintErrorBeanMapper.SEVERITY_ERROR, 100);
    }

    @Test
    public void testMappingRowByRow() {
        SourceRef source = SourceRef.of("/app/order.constraint.xml", 12, 3, "attr", "node-1");
        io.nop.constraint.model.ConstraintDiagnostic cause = diagnostic(
                "TEST_CAUSE_CODE", "Cause message key", Map.of(), ConstraintSeverity.WARN,
                DataPath.of("items[2]"), null, null, null, Disposition.EVALUATED);
        io.nop.constraint.model.ConstraintDiagnostic diagnostic = diagnostic(
                "TEST_ROW_CODE", "Row message key {dataPath}", Map.of("authored", "v1"),
                ConstraintSeverity.ERROR, DataPath.of("items"), source, "c1", "ob1",
                Disposition.EVALUATED, List.of(cause));

        ErrorBean bean = ConstraintErrorBeanMapper.toErrorBean(diagnostic, "en");

        assertEquals("TEST_ROW_CODE", bean.getErrorCode());
        assertEquals(100, bean.getSeverity());
        assertTrue(bean.isResolved());
        assertEquals("v1", bean.getParam("authored"));
        assertEquals("items", bean.getParam("dataPath"));
        assertEquals("c1", bean.getParam("constraintId"));
        assertEquals("ob1", bean.getParam("obligationId"));
        assertEquals("/app/order.constraint.xml", bean.getParam("sourcePath"));
        assertEquals(12, bean.getParam("line"));
        assertEquals("attr", bean.getParam("attr"));
        assertNotNull(bean.getSourceLocation());
        assertTrue(bean.getSourceLocation().contains("/app/order.constraint.xml"),
                () -> "sourceLocation must carry the source path, got " + bean.getSourceLocation());

        // messageKey has no i18n entry: the key itself is the template fallback with params
        // interpolation (row key contains {dataPath}).
        assertEquals("Row message key items", bean.getDescription());

        // causes map to details recursively.
        assertEquals(1, bean.getDetails().size());
        ErrorBean causeBean = bean.getDetails().get("TEST_CAUSE_CODE");
        assertNotNull(causeBean);
        assertEquals(50, causeBean.getSeverity());
        assertEquals("items[2]", causeBean.getParam("dataPath"));
        assertTrue(causeBean.isResolved());
        assertEquals("Cause message key", causeBean.getDescription());
    }

    @Test
    public void testI18nMessageKeyResolvedNotCodeTranslation() {
        io.nop.constraint.model.ConstraintDiagnostic diagnostic = diagnostic(
                CODE, MESSAGE_KEY, Map.of(), ConstraintSeverity.WARN, DataPath.of("x"),
                null, null, null, Disposition.EVALUATED);

        ErrorBean bean = ConstraintErrorBeanMapper.toErrorBean(diagnostic, "en");

        // errorCode stays the stable code; description uses the messageKey translation.
        assertEquals(CODE, bean.getErrorCode());
        assertEquals(MESSAGE_KEY_TEXT, bean.getDescription());
        assertTrue(bean.isResolved());

        // Passing through DefaultValidationErrorCollector must not re-translate by errorCode.
        DefaultValidationErrorCollector collector = new DefaultValidationErrorCollector(100);
        collector.addError(bean);
        assertEquals(1, collector.getErrors().size());
        ErrorBean collected = collector.getErrors().get(0);
        assertEquals(MESSAGE_KEY_TEXT, collected.getDescription());
        assertEquals(CODE, collected.getErrorCode());
        assertTrue(collected.isResolved());
    }

    @Test
    public void testUnresolvedMessageKeyFallsBackToTemplate() {
        String templateKey = "No registered message for {value} at {dataPath}";
        io.nop.constraint.model.ConstraintDiagnostic diagnostic = diagnostic(
                "TEST_FALLBACK_CODE", templateKey, Map.of("value", 7), ConstraintSeverity.WARN,
                DataPath.of("p"), null, null, null, Disposition.EVALUATED);

        ErrorBean bean = ConstraintErrorBeanMapper.toErrorBean(diagnostic, "en");

        assertEquals("No registered message for 7 at p", bean.getDescription());
    }

    @Test
    public void testListCollectorDoesNotResolveErrorBean() {
        // An unresolved bean (description derived only by errorCode lookup) handed to a
        // ListValidationErrorCollector stays unresolved: that collector never resolves, so an
        // unresolved bean is not usable as a final result.
        ErrorBean unresolved = new ErrorBean(MESSAGE_KEY);
        ListValidationErrorCollector collector = new ListValidationErrorCollector();
        collector.addError(unresolved);

        assertNull(collector.getErrors().get(0).getDescription(),
                "ListValidationErrorCollector must not resolve the description");
        assertFalse(collector.getErrors().get(0).isResolved());
    }

    @Test
    public void testWaivedAndNotRegisteredExcludedFromEffectiveDiagnostics() {
        io.nop.constraint.model.ConstraintDiagnostic evaluated = diagnostic(
                "TEST_KEEP", "Keep me", Map.of(), ConstraintSeverity.WARN, DataPath.NONE,
                null, null, null, Disposition.EVALUATED);
        io.nop.constraint.model.ConstraintDiagnostic waived = diagnostic(
                "TEST_WAIVED", "Waived", Map.of(), ConstraintSeverity.WARN, DataPath.NONE,
                null, null, null, Disposition.WAIVED);
        io.nop.constraint.model.ConstraintDiagnostic notRegistered = diagnostic(
                "TEST_NOT_REGISTERED", "Not registered", Map.of(), ConstraintSeverity.WARN,
                DataPath.NONE, null, null, null, Disposition.NOT_REGISTERED);

        List<ErrorBean> beans = ConstraintErrorBeanMapper.toErrorBeans(
                List.of(evaluated, waived, notRegistered), "en");

        assertEquals(1, beans.size());
        assertEquals("TEST_KEEP", beans.get(0).getErrorCode());

        ListValidationErrorCollector collector = new ListValidationErrorCollector();
        ConstraintErrorBeanMapper.toCollector(List.of(evaluated, waived, notRegistered), "en",
                collector);
        assertEquals(1, collector.getErrors().size());
    }

    @Test
    public void testI18nResourceFileRegisteredForUnknownCode() {
        // The module i18n resource must be discoverable through the ErrorMessageManager path used
        // by the mapper (VFS /i18n/en).
        String description = ErrorMessageManager.instance().getErrorDescription("en",
                ConstraintErrors.MESSAGE_UNKNOWN, Map.of("dataPath", "root"));
        assertNotNull(description);
        assertTrue(description.contains("fail-closed"),
                () -> "unexpected description for unknown key: " + description);
        assertTrue(description.contains("root"));

        for (String key : new String[]{ConstraintErrors.MESSAGE_TYPE, ConstraintErrors.MESSAGE_REF,
                ConstraintErrors.MESSAGE_REQUIRED, ConstraintErrors.MESSAGE_UNIQUE,
                ConstraintErrors.MESSAGE_SIZE, ConstraintErrors.MESSAGE_SORTED,
                ConstraintErrors.MESSAGE_CASE}) {
            assertNotNull(ErrorMessageManager.instance().getErrorDescription("en", key, Map.of()),
                    () -> "missing i18n entry for " + key);
        }
    }

    @Test
    public void testCollectorAddErrorThrowsPropagatesThroughMapper() {
        io.nop.constraint.model.ConstraintDiagnostic diagnostic = diagnostic(
                "TEST_PROP", "Propagated", Map.of(), ConstraintSeverity.WARN, DataPath.NONE,
                null, null, null, Disposition.EVALUATED);
        IValidationErrorCollector collector = new IValidationErrorCollector() {
            @Override
            public void addError(ErrorBean error) {
                throw new IllegalStateException("collector rejected the error");
            }
        };

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> ConstraintErrorBeanMapper.toCollector(List.of(diagnostic), "en", collector));
    }

    private static io.nop.constraint.model.ConstraintDiagnostic diagnostic(
            String code, String messageKey, Map<String, Object> params, ConstraintSeverity severity,
            DataPath dataPath, SourceRef source, String constraintId, String obligationId,
            Disposition disposition, List<io.nop.constraint.model.ConstraintDiagnostic> causes) {
        return ConstraintModels.diagnosticOf(code, messageKey, params, severity, dataPath, source,
                constraintId, obligationId, causes, disposition);
    }

    private static io.nop.constraint.model.ConstraintDiagnostic diagnostic(
            String code, String messageKey, Map<String, Object> params, ConstraintSeverity severity,
            DataPath dataPath, SourceRef source, String constraintId, String obligationId,
            Disposition disposition) {
        return diagnostic(code, messageKey, params, severity, dataPath, source, constraintId,
                obligationId, disposition, List.of());
    }
}
