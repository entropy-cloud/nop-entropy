/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.conformance;

import io.nop.api.core.beans.ErrorBean;
import io.nop.constraint.core.ConstraintModelCompiler;
import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.constraint.core.engine.ConstraintEngine;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.EvalOutcome;
import io.nop.constraint.model.dsl.ConstraintDslModel;
import io.nop.constraint.nop.ConstraintIValidatorAdapter;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.model.validator.DefaultValidationErrorCollector;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.core.unittest.BaseTestCase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI11 conformance: the authoring surface shapes found weak or missing by the Phase 1 mapping
 * audit, exercised through the full XML resource path (design 04 section 7, rows 19-23):
 * xdsl load &rarr; {@link ConstraintModelCompiler} &rarr; {@link ConstraintEngine}, plus the
 * end-to-end chain A (XML &rarr; compiler &rarr; engine &rarr; adapter &rarr;
 * DefaultValidationErrorCollector ErrorBeans).
 *
 * <p>Authoring contract pinned here: a {@code <check>} takes exactly one predicate child
 * ({@code <expr>} XOR {@code <filter>}); gating of a body expr is authored via {@code <when>}.</p>
 *
 * <p>The model under test is {@code /nop/constraint/test/conformance.constraint.xml}.</p>
 */
public class TestConformanceAuthoringXml extends BaseTestCase {

    private static final String PATH = "/nop/constraint/test/conformance.constraint.xml";

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    private static ConstraintModel compileModel() {
        ConstraintDslModel dsl = (ConstraintDslModel) ResourceComponentManager.instance()
                .loadComponentModel(PATH);
        return new ConstraintModelCompiler().compile(dsl);
    }

    private static ConstraintResult validate(Object value, Map<String, Object> params) {
        ConstraintValidationContext ctx = ConstraintValidationContext.builder()
                .params(params == null ? Map.of() : params)
                .build();
        return ConstraintEngine.validate(value, compileModel(), ctx);
    }

    private static Map<String, Object> obj(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2)
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        return map;
    }

    /** a value that satisfies every check of the conformance resource */
    private static Object good(String name, String kind, Map<String, Object> params) {
        return obj("name", name, "kind", kind, "items", items(10, 20),
                "amounts", List.of(10.0, 20.0));
    }

    private static List<Object> items(int... amounts) {
        List<Object> list = new ArrayList<>();
        for (int amount : amounts)
            list.add(obj("status", "ACTIVE", "amount", (double) amount));
        return list;
    }

    @Test
    public void testXmlCompilesToCanonicalPlanWithDerivedAggregates() {
        ConstraintModel model = compileModel();
        assertEquals("test.Object", model.targetType());
        assertEquals(4, model.derivedProperties().size());
        assertEquals(1, model.params().size());
        assertTrue(model.source().sourcePath().endsWith("conformance.constraint.xml"));
    }

    @Test
    public void testAllChecksSatisfiedOnGoodValue() {
        ConstraintResult result = validate(good("ok", "OTHER", Map.of("maxItems", 1)),
                Map.of("maxItems", 1));
        assertEquals(EvalOutcome.SATISFIED, result.outcome(), String.valueOf(result.diagnostics()));
    }

    @Test
    public void testWhenGuardFalseViaXmlIsNotApplicable() {
        // name = 'bad' violates the whenGate body whenever the guard passes; with maxItems = 0
        // the authored <when>maxItems > 0</when> guard is false, so the gate must skip the body
        // and the whole tree must stay SATISFIED (NOT_APPLICABLE is not a violation)
        ConstraintResult result = validate(good("bad", "OTHER", Map.of("maxItems", 0)),
                Map.of("maxItems", 0));
        assertEquals(EvalOutcome.SATISFIED, result.outcome(),
                "a false <when> guard must skip the body without violation: "
                        + result.diagnostics());
        assertTrue(result.isValid(), "NOT_APPLICABLE must be accepted by isValid()");
    }

    @Test
    public void testWhenGuardUnknownViaXmlIsUnknown() {
        // no maxItems param: the guard variable resolves to UNKNOWN, the gated rule is UNKNOWN
        ConstraintResult result = validate(good("ok", "OTHER", null), null);
        assertEquals(EvalOutcome.UNKNOWN, result.outcome(), String.valueOf(result.diagnostics()));
    }

    @Test
    public void testWhenGuardTrueViaXmlEvaluatesBody() {
        ConstraintResult result = validate(good("bad", "OTHER", Map.of("maxItems", 1)),
                Map.of("maxItems", 1));
        assertEquals(EvalOutcome.VIOLATED, result.outcome());
        assertTrue(result.diagnostics().stream()
                        .anyMatch(d -> d.code().equals("conf.whenGate")),
                () -> String.valueOf(result.diagnostics()));
    }

    @Test
    public void testDataDrivenWhenGateViaXml() {
        // the <when>kind == 'TRACKED'</when> guard on the check is data-driven: only tracked
        // rows check name != null. maxItems = 0 keeps the param-driven whenGate NOT_APPLICABLE
        // so the diagnostic here comes from this gate alone.
        Map<String, Object> params = Map.of("maxItems", 0);
        ConstraintResult skipped = validate(good("bad", "OTHER", params), params);
        assertTrue(skipped.diagnostics().stream()
                        .noneMatch(d -> d.code().equals("conf.dataWhenGate")),
                "untracked rows must skip the data-driven gate: "
                        + String.valueOf(skipped.diagnostics()));

        ConstraintResult violated = validate(good(null, "TRACKED", params), params);
        assertEquals(EvalOutcome.VIOLATED, violated.outcome());
        assertEquals("conf.dataWhenGate", violated.diagnostics().get(0).code());
    }

    @Test
    public void testCheckFilterEqPredicateViaXml() {
        // <check><filter><eq name="kind" value="OTHER"/></filter></check>: the filter-bean op IS
        // the check predicate
        Map<String, Object> params = Map.of("maxItems", 1);
        ConstraintResult ok = validate(good("ok", "OTHER", params), params);
        assertTrue(ok.diagnostics().stream()
                        .noneMatch(d -> d.code().equals("conf.filterGate")),
                String.valueOf(ok.diagnostics()));
        ConstraintResult violated = validate(good("ok", "SPECIAL", params), params);
        assertTrue(violated.diagnostics().stream()
                        .anyMatch(d -> d.code().equals("conf.filterGate")),
                "the structured eq predicate must be violated for kind=SPECIAL: "
                        + String.valueOf(violated.diagnostics()));
    }

    @Test
    public void testCheckFilterExprEscapeHatchViaXml() {
        // <check><filter><expr>items.size() == 2</expr></filter></check>: the escape hatch
        // source is opaque but must evaluate element-relative names against the validated value
        Map<String, Object> params = Map.of("maxItems", 1);
        ConstraintResult ok = validate(good("ok", "OTHER", params), params);
        assertTrue(ok.diagnostics().stream()
                        .noneMatch(d -> d.code().equals("conf.filterExprGate")),
                String.valueOf(ok.diagnostics()));
        List<Object> oneItem = new ArrayList<>(items(10));
        Object value = obj("name", "ok", "kind", "OTHER", "items", oneItem,
                "amounts", List.of(10.0, 20.0));
        ConstraintResult violated = validate(value, params);
        assertTrue(violated.diagnostics().stream()
                        .anyMatch(d -> d.code().equals("conf.filterExprGate")),
                "a single-item value must violate the escape-hatch predicate: "
                        + String.valueOf(violated.diagnostics()));
    }

    @Test
    public void testAggregatesCountSumMinMaxViaXml() {
        Map<String, Object> params = Map.of("maxItems", 1);
        // items 10 + 20 = 30 (sum), min 10, max 20, two ACTIVE rows (count, filtered by the
        // aggregate <filter>)
        ConstraintResult satisfied = validate(good("ok", "OTHER", params), params);
        assertEquals(EvalOutcome.SATISFIED, satisfied.outcome(),
                "count=2 sum=30 min=10 max=20 must satisfy all aggregate checks: "
                        + satisfied.diagnostics());

        // break the count: only one ACTIVE row -> conf.agg.count violated
        List<Object> oneActive = new ArrayList<>(items(10));
        oneActive.add(obj("status", "INACTIVE", "amount", 20));
        Object value = obj("name", "ok", "kind", "OTHER", "items", oneActive);
        ConstraintResult violated = validate(value, params);
        assertEquals(EvalOutcome.VIOLATED, violated.outcome());
        assertTrue(violated.diagnostics().stream()
                        .anyMatch(d -> d.code().equals("conf.agg.count")),
                String.valueOf(violated.diagnostics()));
    }

    @Test
    public void testOpaqueExprEvaluatesAtRuntimeViaXml() {
        // items.size() is a method call: lowered to an opaque expr (legal in bool position) and
        // evaluated by the engine at runtime
        Map<String, Object> params = Map.of("maxItems", 1);
        ConstraintResult satisfied = validate(good("ok", "OTHER", params), params);
        assertEquals(EvalOutcome.SATISFIED, satisfied.outcome(),
                "opaque expr items.size() >= 0 must evaluate to true at runtime: "
                        + satisfied.diagnostics());
    }

    @Test
    public void testEndToEndXmlToErrorBeansThroughAdapter() {
        // chain A: authored XML resource -> compiler -> engine -> ConstraintIValidatorAdapter
        // -> DefaultValidationErrorCollector. The engine reports one violation per failing
        // allOf run (sound short-circuit), so each value pins one authored diagnostic; the
        // ErrorBean must carry the authored code, authored severity and resource provenance.
        ConstraintIValidatorAdapter<Object> adapter = adapterWithParams(Map.of("maxItems", 1));

        // whenGate fires first (param guard true, name violated)
        DefaultValidationErrorCollector collector = new DefaultValidationErrorCollector(100);
        adapter.validate(good(null, "TRACKED", Map.of("maxItems", 1)), collector);
        assertEquals(1, collector.getErrors().size(),
                () -> String.valueOf(collector.getErrors()));
        ErrorBean bean = collector.getErrors().get(0);
        assertEquals("conf.whenGate", bean.getErrorCode());
        assertEquals(50, bean.getSeverity(), "authored severity WARN maps to 50");
        assertTrue(bean.isResolved(), "beans must be marked resolved to prevent re-translation");
        assertEquals("name", bean.getParam("dataPath"));
        assertEquals("whenGate", bean.getParam("constraintId"));
        assertNotNull(bean.getParam("obligationId"));
        assertNotNull(bean.getSourceLocation(), "source provenance must survive the chain");
        assertTrue(String.valueOf(bean.getSourceLocation()).contains("conformance.constraint.xml"),
                () -> "sourceLocation must come from the authored resource, got "
                        + bean.getSourceLocation());
        assertEquals("conf.whenGate", bean.getDescription(),
                "the authored message falls back to the code template when no i18n entry exists");

        // a different gate fires when the earlier one passes: the filter-bean eq predicate
        DefaultValidationErrorCollector filterCollector = new DefaultValidationErrorCollector(100);
        adapter.validate(good("ok", "SPECIAL", Map.of("maxItems", 1)), filterCollector);
        assertEquals(1, filterCollector.getErrors().size(),
                () -> String.valueOf(filterCollector.getErrors()));
        assertEquals("conf.filterGate", filterCollector.getErrors().get(0).getErrorCode());
        assertEquals(50, filterCollector.getErrors().get(0).getSeverity());
    }

    @Test
    public void testEndToEndXmlUnknownIsNotCollectedByDefault() {
        // the adapter's default INDETERMINATE policy keeps UNKNOWN from synthesizing a bean
        ConstraintIValidatorAdapter<Object> adapter = adapterWithParams(null);
        DefaultValidationErrorCollector collector = new DefaultValidationErrorCollector(100);
        adapter.validate(good("ok", "OTHER", null), collector);
        assertEquals(0, collector.getErrors().size(),
                () -> String.valueOf(collector.getErrors()));
    }

    private static ConstraintIValidatorAdapter<Object> adapterWithParams(Map<String, Object> params) {
        ConstraintValidationContext ctx = ConstraintValidationContext.builder()
                .params(params == null ? Map.of() : params)
                .build();
        return new ConstraintIValidatorAdapter<>(compileModel(), ctx);
    }
}
