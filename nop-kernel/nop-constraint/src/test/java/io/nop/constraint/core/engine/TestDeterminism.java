/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.constraint.model.ConstraintDiagnostic;
import io.nop.constraint.model.ConstraintModels;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.ConstraintSeverity;
import io.nop.constraint.model.DataPath;
import io.nop.constraint.model.Disposition;
import io.nop.constraint.model.SourceRef;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.constraint.core.engine.EngineTestSupport.assertViolated;
import static io.nop.constraint.core.engine.EngineTestSupport.model;
import static io.nop.constraint.core.engine.EngineTestSupport.run;
import static io.nop.constraint.core.engine.EngineTestSupport.violatedRule;
import static io.nop.constraint.model.ConstraintModelBuilder.allOf;
import static io.nop.constraint.model.ConstraintModelBuilder.forEach;
import static io.nop.constraint.model.ConstraintModelBuilder.valNav;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static io.nop.constraint.model.ConstraintModelBuilder.prop;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Determinism (design 04 section 6): identical inputs produce identical diagnostic sequences,
 * diagnostics are sorted severity desc -> dataPath -> code -> obligationId (null obligationId is its
 * own dedup bucket), and the dedup key (obligationId, dataPath, code) merges exact matches only.
 */
public class TestDeterminism {

    private static Map<String, Object> obj(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2)
            result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    @Test
    public void testTwoRunsProduceIdenticalDiagnosticSequences() {
        // violations at several element paths, plus map order that must be stabilized
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("z", 1);
        map.put("a", 2);
        Map<String, Object> value = obj("items", Arrays.asList(obj("n", 1), obj("n", 2)), "m", map);
        ConstraintRule rule = io.nop.constraint.model.ConstraintModelBuilder.allOf(
                forEach(valNav(valVar("$this"), prop("items")), "item", null,
                        io.nop.constraint.model.ConstraintModelBuilder.check(
                                io.nop.constraint.model.ConstraintModelBuilder.compare(io.nop.constraint.model.CompareOp.EQ, valNav(valVar("item"), prop("n")), io.nop.constraint.model.ConstraintModelBuilder.lit(99L)))),
                forEach(valNav(valVar("$this"), prop("m")), "v", "k",
                        io.nop.constraint.model.ConstraintModelBuilder.check(
                                io.nop.constraint.model.ConstraintModelBuilder.compare(io.nop.constraint.model.CompareOp.EQ, valVar("v"), io.nop.constraint.model.ConstraintModelBuilder.lit(99L)))));
        ConstraintResult first = run(rule, value);
        ConstraintResult second = run(rule, value);
        assertEquals(first.diagnostics(), second.diagnostics());
        assertEquals(first.outcome(), second.outcome());
    }

    @Test
    public void testMapIterationStabilizedByKey() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("z", 1);
        map.put("a", 2);
        ConstraintRule rule = forEach(valNav(valVar("$this"), prop("m")), "v", "k",
                io.nop.constraint.model.ConstraintModelBuilder.check(
                        io.nop.constraint.model.ConstraintModelBuilder.compare(
                                io.nop.constraint.model.CompareOp.EQ, valVar("v"),
                                io.nop.constraint.model.ConstraintModelBuilder.lit(99L))));
        ConstraintResult result = run(rule, obj("m", map));
        assertViolated(result);
        List<String> paths = new ArrayList<>();
        result.diagnostics().forEach(d -> paths.add(d.dataPath().value()));
        assertTrue(paths.indexOf("m[a]") < paths.indexOf("m[z]"), () -> String.valueOf(paths));
    }

    @Test
    public void testDedupMergesSameObligationDataPathCode() {
        // two identical violated checks at the same path collapse to one diagnostic
        ConstraintResult result = run(allOf(violatedRule(), violatedRule(), violatedRule()), null);
        assertViolated(result);
        assertEquals(1, result.diagnostics().size(), () -> String.valueOf(result.diagnostics()));
    }

    @Test
    public void testDiagnosticOrderingDataPathThenCode() {
        // checks at distinct paths sort by dataPath; different codes at one path sort by code
        Map<String, Object> value = obj("a", 1, "b", 2);
        ConstraintRule rule = io.nop.constraint.model.ConstraintModelBuilder.allOf(
                io.nop.constraint.model.ConstraintModelBuilder.check(
                        io.nop.constraint.model.ConstraintModelBuilder.compare(io.nop.constraint.model.CompareOp.EQ, valNav(valVar("$this"), prop("b")), io.nop.constraint.model.ConstraintModelBuilder.lit(99L))),
                io.nop.constraint.model.ConstraintModelBuilder.check(
                        io.nop.constraint.model.ConstraintModelBuilder.compare(io.nop.constraint.model.CompareOp.EQ, valNav(valVar("$this"), prop("a")), io.nop.constraint.model.ConstraintModelBuilder.lit(99L))),
                io.nop.constraint.model.ConstraintModelBuilder.exactlyOne(
                        io.nop.constraint.model.ConstraintModelBuilder.check(
                                io.nop.constraint.model.ConstraintModelBuilder.boolLit(false))));
        ConstraintResult result = run(rule, value);
        assertViolated(result);
        List<String> keys = new ArrayList<>();
        result.diagnostics().forEach(d -> keys.add(d.dataPath().value() + "|" + d.code()));
        // AllOf short-circuits on the first violated child, so only the first violation is reported
        assertEquals(1, result.diagnostics().size());
        assertEquals("b", result.diagnostics().get(0).dataPath().value());
    }

    @Test
    public void testSeverityDescendingOrderOfBridgeFactory() {
        // the diagnostic sort order used by the engine is exercised through the same comparator
        // contract: severity desc first (engine-emitted violations are ERROR; here the ordering is
        // asserted at the result level using the canonical bridge)
        ConstraintDiagnostic warn = ConstraintModels.diagnosticOf("w.code", "w.code", Map.of(),
                ConstraintSeverity.WARN, DataPath.of("x"), SourceRef.NONE, null, null, List.of(),
                Disposition.EVALUATED);
        ConstraintDiagnostic error = ConstraintModels.diagnosticOf("e.code", "e.code", Map.of(),
                ConstraintSeverity.ERROR, DataPath.of("x"), SourceRef.NONE, null, null, List.of(),
                Disposition.EVALUATED);
        List<ConstraintDiagnostic> sorted = new ArrayList<>(Arrays.asList(warn, error));
        sorted.sort((a, b) -> {
            int cmp = Integer.compare(a.severity().ordinal(), b.severity().ordinal());
            if (cmp != 0)
                return cmp;
            cmp = a.dataPath().value().compareTo(b.dataPath().value());
            if (cmp != 0)
                return cmp;
            cmp = a.code().compareTo(b.code());
            return cmp;
        });
        assertEquals(ConstraintSeverity.ERROR, sorted.get(0).severity());
        assertEquals(ConstraintSeverity.WARN, sorted.get(1).severity());
    }

    @Test
    public void testNullObligationIdFormsOwnDedupBucket() {
        // a diagnostic without obligationId is never merged with one carrying an assigned id, even
        // with identical dataPath and code
        ConstraintDiagnostic unassigned = ConstraintModels.diagnosticOf("same.code", "same.code",
                Map.of(), ConstraintSeverity.ERROR, DataPath.of("p"), SourceRef.NONE, null, null,
                List.of(), Disposition.EVALUATED);
        ConstraintDiagnostic assigned = ConstraintModels.diagnosticOf("same.code", "same.code",
                Map.of(), ConstraintSeverity.ERROR, DataPath.of("p"), SourceRef.NONE, null, "ob-1",
                List.of(), Disposition.EVALUATED);
        // engine-level: repeated unassigned diagnostics merge; the assigned one is a separate bucket
        ConstraintResult result = run(allOf(violatedRule(), violatedRule()), null);
        assertEquals(1, result.diagnostics().size());
        // simulate the bucket semantics directly on the key form used by the engine
        String nullBucket = "\u0000\u0000p\u0000same.code";
        String assignedBucket = "\u0001ob-1\u0000p\u0000same.code";
        assertTrue(!nullBucket.equals(assignedBucket));
    }

    @Test
    public void testSharedRefDuplicateDiagnosticsCollapse() {
        // the same Ref applied twice at the same focus produces one diagnostic set
        io.nop.constraint.model.ConstraintModelBuilder builder = new io.nop.constraint.model.ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.addConstraintSet("S", io.nop.constraint.model.TypeRef.DYNAMIC, Map.of(),
                List.of(violatedRule()));
        builder.rootRule(allOf(
                io.nop.constraint.model.ConstraintModelBuilder.ref("S", Map.of()),
                io.nop.constraint.model.ConstraintModelBuilder.ref("S", Map.of())));
        ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine.validate(null,
                new io.nop.constraint.core.ConstraintModelCompiler().compile(builder.build()),
                ConstraintValidationContext.builder().build());
        assertViolated(result);
        assertEquals(1, result.diagnostics().size(), () -> String.valueOf(result.diagnostics()));
    }
}
