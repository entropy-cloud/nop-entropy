/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.nop;

import io.nop.api.core.beans.ErrorBean;
import io.nop.api.core.exceptions.NopRebuildException;
import io.nop.api.core.validate.IValidationErrorCollector;
import io.nop.api.core.validate.ListValidationErrorCollector;
import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.constraint.core.FactResult;
import io.nop.constraint.core.IFactResolver;
import io.nop.constraint.model.ConstraintModels;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.ConstraintSeverity;
import io.nop.constraint.model.DataPath;
import io.nop.constraint.model.Disposition;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.i18n.I18nMessageManager;
import io.nop.core.model.validator.DefaultValidationErrorCollector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static io.nop.constraint.core.engine.EngineTestSupport.contextWithFacts;
import static io.nop.constraint.core.engine.EngineTestSupport.model;
import static io.nop.constraint.core.engine.EngineTestSupport.violatedRule;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Adapter behavior (design
 * {@code ai-dev/design/nop-constraint/04-runtime-and-integration.md} section 3.1/3.3): fatal
 * severity boundaries, collector exception propagation, FAIL_CLOSED/INDETERMINATE unknown
 * branches, real-async validateAsync delegation, and the compile-model-to-collector integration
 * path.
 */
public class TestConstraintIValidatorAdapter {

    private static final String AUTHORED_KEY = "nop.err.constraint.test.authored";
    private static final String AUTHORED_TEXT = "Authored check message from i18n";

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
        Map<String, String> messages = new HashMap<>();
        messages.put(AUTHORED_KEY, AUTHORED_TEXT);
        I18nMessageManager.instance().registerMessages("en", messages);
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    private static IFactResolver pendingFacts(CompletableFuture<FactResult> stage) {
        return new IFactResolver() {
            @Override
            public FactResult resolve(String name, List<Object> args) {
                return FactResult.pending();
            }

            @Override
            public CompletableFuture<FactResult> resolveAsync(String name, List<Object> args) {
                return stage;
            }
        };
    }

    private static ConstraintValidationContext failClosed(IFactResolver facts) {
        return ConstraintValidationContext.builder()
                .facts(facts)
                .unknownPolicy(ConstraintValidationContext.UnknownPolicy.FAIL_CLOSED)
                .build();
    }

    @Test
    public void testFatalSeverityThrowsAndIsNotCollected() {
        ConstraintIValidatorAdapter<Object> adapter =
                new ConstraintIValidatorAdapter<>(model(violatedRule()), contextWithFacts(null));
        DefaultValidationErrorCollector collector = new DefaultValidationErrorCollector(100);

        NopRebuildException exception = assertThrows(NopRebuildException.class,
                () -> adapter.validate(null, collector));
        assertNotNull(exception);
        assertTrue(collector.getErrors().isEmpty(),
                "a fatal ERROR diagnostic must not be collected after the throw");
    }

    @Test
    public void testWarnAndInfoAreCollectedByFatalCollector100() {
        // Synthetic diagnostics through the same mapping pipeline: DefaultValidationErrorCollector(100)
        // collects WARN(50)/INFO(10) but throws for ERROR(100).
        io.nop.constraint.model.ConstraintDiagnostic warn = diagnostic(
                "TEST_WARN", "Warn text", ConstraintSeverity.WARN, DataPath.of("a"));
        io.nop.constraint.model.ConstraintDiagnostic info = diagnostic(
                "TEST_INFO", "Info text", ConstraintSeverity.INFO, DataPath.of("b"));
        io.nop.constraint.model.ConstraintDiagnostic error = diagnostic(
                "TEST_ERROR", "Error text", ConstraintSeverity.ERROR, DataPath.of("c"));

        DefaultValidationErrorCollector collector = new DefaultValidationErrorCollector(100);
        ConstraintErrorBeanMapper.toCollector(List.of(warn, info), "en", collector);
        assertEquals(2, collector.getErrors().size());
        assertEquals(50, collector.getErrors().get(0).getSeverity());
        assertEquals(10, collector.getErrors().get(1).getSeverity());

        assertThrows(NopRebuildException.class,
                () -> ConstraintErrorBeanMapper.toCollector(List.of(error), "en", collector));
    }

    @Test
    public void testThrowErrorCollectorThrowsForAnySeverity() {
        io.nop.constraint.model.ConstraintDiagnostic warn = diagnostic(
                "TEST_THROW", "Warn text", ConstraintSeverity.WARN, DataPath.NONE);

        assertThrows(NopRebuildException.class,
                () -> ConstraintErrorBeanMapper.toCollector(List.of(warn), "en",
                        IValidationErrorCollector.THROW_ERROR));
    }

    @Test
    public void testCollectorExceptionPropagatesUnswallowed() {
        ConstraintIValidatorAdapter<Object> adapter =
                new ConstraintIValidatorAdapter<>(model(violatedRule()), contextWithFacts(null));
        IValidationErrorCollector failing = new IValidationErrorCollector() {
            @Override
            public void addError(ErrorBean error) {
                throw new IllegalStateException("collector rejected the error");
            }
        };

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> adapter.validate(null, failing));
        assertEquals("collector rejected the error", exception.getMessage());
    }

    @Test
    public void testFailClosedUnknownSynthesizesUnknownViolation() {
        CompletableFuture<FactResult> neverCompleted = new CompletableFuture<>();
        ConstraintIValidatorAdapter<Object> adapter =
                new ConstraintIValidatorAdapter<>(model(unknownCheckRule()),
                        failClosed(pendingFacts(neverCompleted)));

        // Severity 100 is fatal for DefaultValidationErrorCollector(100): the synthetic violation
        // must abort validation.
        assertThrows(NopRebuildException.class,
                () -> adapter.validate(null, new DefaultValidationErrorCollector(100)));

        ListValidationErrorCollector collector = new ListValidationErrorCollector();
        adapter.validate(null, collector);
        // The engine's own fact-UNKNOWN diagnostic plus the adapter-synthesized fail-closed
        // violation both reach the collector.
        assertEquals(2, collector.getErrors().size());
        ErrorBean bean = collector.getErrors().stream()
                .filter(b -> ConstraintErrors.ERR_CONSTRAINT_UNKNOWN.equals(b.getErrorCode()))
                .findFirst().orElse(null);
        assertNotNull(bean, "the synthetic ERR_CONSTRAINT_UNKNOWN violation must be reported");
        assertTrue(bean.isResolved());
        assertEquals(100, bean.getSeverity());
        assertNotNull(bean.getDescription());
        // dataPath and obligationId are set for ordering/dedup and surface in params.
        assertEquals("", bean.getParam("dataPath"));
        assertEquals(ConstraintErrors.OBLIGATION_UNKNOWN, bean.getParam("obligationId"));
    }

    @Test
    public void testIndeterminateUnknownKeepsNoSyntheticViolation() {
        CompletableFuture<FactResult> neverCompleted = new CompletableFuture<>();
        ConstraintValidationContext context = ConstraintValidationContext.builder()
                .facts(pendingFacts(neverCompleted))
                .unknownPolicy(ConstraintValidationContext.UnknownPolicy.INDETERMINATE)
                .build();
        ConstraintModel compiledModel = model(unknownCheckRule());
        ConstraintIValidatorAdapter<Object> adapter = new ConstraintIValidatorAdapter<>(compiledModel, context);

        ListValidationErrorCollector collector = new ListValidationErrorCollector();
        adapter.validate(null, collector);
        assertTrue(collector.getErrors().stream()
                .noneMatch(b -> ConstraintErrors.ERR_CONSTRAINT_UNKNOWN.equals(b.getErrorCode())),
                "INDETERMINATE must not fabricate a synthetic violation");

        // The result still is not valid: UNKNOWN is not satisfied.
        ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine.validate(null,
                compiledModel, context);
        assertFalse(result.isValid());
    }

    @Test
    public void testValidateAsyncAwaitsRealAsyncFact() {
        CompletableFuture<FactResult> stage = CompletableFuture.supplyAsync(() -> {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while resolving the async fact", e);
            }
            return FactResult.value(Boolean.FALSE);
        });
        ConstraintValidationContext context = ConstraintValidationContext.builder()
                .facts(pendingFacts(stage))
                .unknownPolicy(ConstraintValidationContext.UnknownPolicy.FAIL_CLOSED)
                .build();
        ConstraintIValidatorAdapter<Object> adapter =
                new ConstraintIValidatorAdapter<>(model(unknownCheckRule()), context);

        ListValidationErrorCollector collector = new ListValidationErrorCollector();
        try {
            adapter.validateAsync(null, collector).toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("async validation failed", e);
        }

        // The asynchronous fact result FALSE was awaited, so the check is VIOLATED (engine check
        // code), not UNKNOWN/FAIL_CLOSED.
        assertEquals(1, collector.getErrors().size());
        assertEquals("nop.constraint.check", collector.getErrors().get(0).getErrorCode());
        assertTrue(stage.isDone());
    }

    @Test
    public void testIntegrationCompileModelToCollector() {
        // WI2 chain: builder draft -> ConstraintModelCompiler.compile -> canonical model, then
        // engine -> adapter -> collector end-to-end.
        ConstraintModel compiledModel = model(violatedRule());
        ConstraintIValidatorAdapter<Object> adapter =
                new ConstraintIValidatorAdapter<>(compiledModel, ConstraintValidationContext.builder().build());

        ListValidationErrorCollector collector = new ListValidationErrorCollector();
        adapter.validate(null, collector);

        assertEquals(1, collector.getErrors().size());
        ErrorBean bean = collector.getErrors().get(0);
        assertEquals("nop.constraint.check", bean.getErrorCode());
        assertEquals(100, bean.getSeverity());
        assertTrue(bean.isResolved());
        assertEquals("Check predicate is violated", bean.getDescription());
        assertEquals("", bean.getParam("dataPath"));
    }

    @Test
    public void testAuthoredMetadataEndToEndThroughAdapter() {
        // Roadmap WI13 / plan 2705: engine -> mapper -> collector with authored metadata. The
        // authored WARN severity is collected by DefaultValidationErrorCollector(100) while an
        // ERROR stays fatal; the authored messageKey resolves via i18n and the errorCode is the
        // authored code.
        io.nop.constraint.model.ConstraintRule.Check warnRule =
                io.nop.constraint.model.ConstraintModelBuilder.check(
                        io.nop.constraint.model.ConstraintModelBuilder.boolLit(false),
                        "c1", "authored.code", AUTHORED_KEY, ConstraintSeverity.WARN);
        ConstraintIValidatorAdapter<Object> adapter =
                new ConstraintIValidatorAdapter<>(model(warnRule),
                        ConstraintValidationContext.builder().locale(java.util.Locale.ENGLISH)
                                .build());

        ListValidationErrorCollector collector = new ListValidationErrorCollector();
        adapter.validate(null, collector);
        assertEquals(1, collector.getErrors().size());
        ErrorBean warnBean = collector.getErrors().get(0);
        assertEquals("authored.code", warnBean.getErrorCode());
        assertEquals(50, warnBean.getSeverity());
        assertEquals(AUTHORED_TEXT, warnBean.getDescription());
        assertTrue(warnBean.isResolved());
        assertEquals("c1", warnBean.getParam("constraintId"));

        // The same authored metadata at ERROR severity is fatal for collector(100): validation
        // throws instead of collecting.
        io.nop.constraint.model.ConstraintRule.Check errorRule =
                io.nop.constraint.model.ConstraintModelBuilder.check(
                        io.nop.constraint.model.ConstraintModelBuilder.boolLit(false),
                        "c1", "authored.code", AUTHORED_KEY, ConstraintSeverity.ERROR);
        ConstraintIValidatorAdapter<Object> fatalAdapter =
                new ConstraintIValidatorAdapter<>(model(errorRule),
                        ConstraintValidationContext.builder().build());
        assertThrows(NopRebuildException.class,
                () -> fatalAdapter.validate(null, new DefaultValidationErrorCollector(100)));
    }

    private static io.nop.constraint.model.ConstraintRule unknownCheckRule() {
        return io.nop.constraint.model.ConstraintModelBuilder.check(
                io.nop.constraint.model.ConstraintModelBuilder.factBool("u", List.of()));
    }

    private static io.nop.constraint.model.ConstraintDiagnostic diagnostic(
            String code, String messageKey, ConstraintSeverity severity, DataPath dataPath) {
        return ConstraintModels.diagnosticOf(code, messageKey, java.util.Map.of(), severity,
                dataPath, null, null, null, java.util.List.of(), Disposition.EVALUATED);
    }

}
