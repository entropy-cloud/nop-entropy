/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.core.ConstraintModelCompiler;
import io.nop.constraint.core.engine.ConstraintEngine;
import io.nop.constraint.model.ConstraintDiagnostic;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.SourceRef;
import io.nop.constraint.nop.ConstraintErrorBeanMapper;
import io.nop.api.core.beans.ErrorBean;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.constraint.model.ConstraintModelBuilder.boolLit;
import static io.nop.constraint.model.ConstraintModelBuilder.check;
import static io.nop.constraint.model.ConstraintModelBuilder.anyOf;
import static io.nop.constraint.model.ConstraintModelBuilder.compare;
import static io.nop.constraint.model.ConstraintModelBuilder.forEach;
import static io.nop.constraint.model.ConstraintModelBuilder.isPresent;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static io.nop.constraint.model.ConstraintModelBuilder.prop;
import static io.nop.constraint.model.ConstraintModelBuilder.valNav;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI8 engine backfill: rule-violation diagnostics carry a non-null obligationId that resolves back
 * to the owning model node via the trace index; two rules violated at the SAME dataPath keep
 * distinct obligationIds (dedup key does not collapse); source and dataPath vary independently;
 * the adapter ErrorBean params carry the obligationId (WI4 integration).
 */
public class TestDiagnosticObligationId {

    private static Map<String, Object> order(String... skus) {
        Map<String, Object> result = new LinkedHashMap<>();
        java.util.List<Map<String, Object>> items = new java.util.ArrayList<>();
        for (String sku : skus) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("sku", sku);
            items.add(item);
        }
        result.put("items", items);
        return result;
    }

    @Test
    public void testViolationDiagnosticsCarryResolvableObligationId() {
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("test.Object");
        ConstraintRule violatedCheck = check(boolLit(false));
        builder.rootRule(violatedCheck);
        ConstraintModel model = new ConstraintModelCompiler().compile(builder.build());
        ConstraintResult result = ConstraintEngine.validate(null, model,
                io.nop.constraint.core.ConstraintValidationContext.builder().build());
        assertEquals(1, result.diagnostics().size(), () -> String.valueOf(result.diagnostics()));
        ConstraintDiagnostic diagnostic = result.diagnostics().get(0);
        assertNotNull(diagnostic.obligationId());
        // resolves back to the owning model node via the trace index
        assertEquals(diagnostic.obligationId(), model.traceIndex().obligationIdOf(violatedCheck));
    }

    @Test
    public void testTwoRulesViolatedAtSameDataPathKeepDistinctIds() {
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("test.Object");
        ConstraintRule first = check(boolLit(false));
        ConstraintRule second = check(compare(io.nop.constraint.model.CompareOp.EQ, lit(1), lit(2)));
        builder.rootRule(anyOf(first, second));
        ConstraintModel model = new ConstraintModelCompiler().compile(builder.build());
        ConstraintResult result = ConstraintEngine.validate(null, model,
                io.nop.constraint.core.ConstraintValidationContext.builder().build());
        // AllOf short-circuits on the first violated child; AnyOf evaluates every branch and
        // aggregates, so both child violations surface as causes of the AnyOf diagnostic
        assertEquals(1, result.diagnostics().size(), () -> String.valueOf(result.diagnostics()));
        List<ConstraintDiagnostic> causes = result.diagnostics().get(0).causes();
        assertEquals(2, causes.size(), () -> String.valueOf(causes));
        // same dataPath, different rules: the dedup key (obligationId, dataPath, code) must not
        // collapse the two child diagnostics
        assertEquals(causes.get(0).dataPath(), causes.get(1).dataPath());
        assertNotEquals(causes.get(0).obligationId(), causes.get(1).obligationId());
        assertEquals(model.traceIndex().obligationIdOf(first), causes.get(0).obligationId());
        assertEquals(model.traceIndex().obligationIdOf(second), causes.get(1).obligationId());
    }

    @Test
    public void testSourceAndDataPathVaryIndependently() {
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.source(SourceRef.of("test/model.xml", 42, 7));
        builder.rootRule(forEach(valNav(valVar("$this"), prop("items")), "item", null,
                check(isPresent(valNav(valVar("item"), prop("sku")),
                        io.nop.constraint.model.PresencePolicy.NOT_BLANK))));
        ConstraintModel model = new ConstraintModelCompiler().compile(builder.build());
        // same model, two different values: the runtime dataPath changes while the model source
        // stays fixed -> the two axes are independent on the diagnostic
        ConstraintResult shortSku = ConstraintEngine.validate(order("A", ""),
                model, io.nop.constraint.core.ConstraintValidationContext.builder().build());
        ConstraintResult otherSku = ConstraintEngine.validate(order("B", "  "),
                model, io.nop.constraint.core.ConstraintValidationContext.builder().build());
        assertEquals(1, shortSku.diagnostics().size(), () -> String.valueOf(shortSku.diagnostics()));
        assertEquals(1, otherSku.diagnostics().size(), () -> String.valueOf(otherSku.diagnostics()));
        ConstraintDiagnostic first = shortSku.diagnostics().get(0);
        ConstraintDiagnostic second = otherSku.diagnostics().get(0);
        assertEquals("items[1].sku", first.dataPath().value());
        assertEquals("items[1].sku", second.dataPath().value());
        assertNotNull(first.obligationId());
        // same obligation, same source, different validation runs
        assertEquals(first.obligationId(), second.obligationId());
        assertEquals(model.source(), first.source());
        assertEquals(first.source(), second.source());
        // and across a different element position the dataPath moves while source and obligation
        // stay fixed
        ConstraintResult shifted = ConstraintEngine.validate(order("", "A"), model,
                io.nop.constraint.core.ConstraintValidationContext.builder().build());
        assertEquals("items[0].sku", shifted.diagnostics().get(0).dataPath().value());
        assertEquals(first.obligationId(), shifted.diagnostics().get(0).obligationId());
        assertEquals(first.source(), shifted.diagnostics().get(0).source());
    }

    @Test
    public void testAdapterErrorBeanParamsCarryObligationId() {
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("test.Object");
        ConstraintRule violatedCheck = check(boolLit(false));
        builder.rootRule(violatedCheck);
        ConstraintModel model = new ConstraintModelCompiler().compile(builder.build());
        ConstraintResult result = ConstraintEngine.validate(null, model,
                io.nop.constraint.core.ConstraintValidationContext.builder().build());
        ErrorBean bean = ConstraintErrorBeanMapper.toErrorBean(result.diagnostics().get(0), "en");
        assertNotNull(bean.getParams());
        assertEquals(result.diagnostics().get(0).obligationId(), bean.getParams().get("obligationId"));
        assertNotNull(bean.getParams().get("obligationId"));
    }
}
