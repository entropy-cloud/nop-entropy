/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.xmeta;

import io.nop.constraint.core.ConstraintModelCompiler;
import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.constraint.core.engine.ConstraintEngine;
import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelDraft;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.EvalOutcome;
import io.nop.constraint.model.PresencePolicy;
import io.nop.constraint.model.ValueExpr;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.unittest.BaseTestCase;
import io.nop.xlang.xmeta.IObjMeta;
import io.nop.xlang.xmeta.SchemaLoader;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static io.nop.constraint.model.ConstraintModelBuilder.and;
import static io.nop.constraint.model.ConstraintModelBuilder.check;
import static io.nop.constraint.model.ConstraintModelBuilder.compare;
import static io.nop.constraint.model.ConstraintModelBuilder.derived;
import static io.nop.constraint.model.ConstraintModelBuilder.isPresent;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static io.nop.constraint.model.ConstraintModelBuilder.prop;
import static io.nop.constraint.model.ConstraintModelBuilder.valNav;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI5 wiring proof: the XMeta resolver is really consumed by the engine through
 * {@code ConstraintValidationContext.schemaResolver} — the engine navigates a bean property and a
 * {@code mapToProp} alias, evaluates a resolver-only computed property, and fails fast to UNKNOWN
 * when the schema id is unresolvable.
 */
public class TestXMetaEngineIntegration extends BaseTestCase {

    private static final String PATH = "/test/wi5-xmeta.xmeta";

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    public static class Target {
        private String name = "tom";

        private Object unionValue;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public Object getUnionValue() {
            return unionValue;
        }

        public void setUnionValue(Object unionValue) {
            this.unionValue = unionValue;
        }
    }

    private static IObjMeta loadMeta() {
        IObjMeta meta = SchemaLoader.loadXMeta(PATH);
        assertNotNull(meta);
        return meta;
    }

    private static ConstraintModel model(String schemaId, ConstraintRule rootRule) {
        ConstraintModelDraft draft = new ConstraintModelDraft();
        draft.setTargetType("test.Wi5ConstraintTarget");
        draft.setSchema(schemaId);
        draft.setRootRule(rootRule);
        return new ConstraintModelCompiler().compile(draft);
    }

    private static ConstraintValidationContext context() {
        IObjMeta meta = loadMeta();
        return ConstraintValidationContext.builder()
                .schemaResolver(XMetaConstraintSchemas.schemaResolver(
                        id -> PATH.equals(id) ? meta : null))
                .propertyResolver(XMetaConstraintSchemas.forProps(meta))
                .build();
    }

    private static ConstraintResult validate(ConstraintModel model, Object value,
                                             ConstraintValidationContext ctx) {
        return ConstraintEngine.validate(value, model, ctx);
    }

    @Test
    public void testEngineNavigatesBeanPropertyAndAlias() {
        // name is a real bean property; userName is its mapToProp alias — both navigable
        ConstraintRule rule = check(and(
                isPresent(valNav(valVar("$this"), prop("name")), PresencePolicy.NOT_BLANK),
                isPresent(valNav(valVar("$this"), prop("userName")), PresencePolicy.NOT_BLANK)));
        ConstraintResult result = validate(model(PATH, rule), new Target(), context());
        assertEquals(EvalOutcome.SATISFIED, result.outcome(), String.valueOf(result.diagnostics()));
    }

    @Test
    public void testEngineEvaluatesResolverComputedProperty() {
        // displayName has no declared derived definition: the resolver answers 'tom-computed'
        ValueExpr computed = derived("displayName");
        ConstraintRule rule = check(compare(CompareOp.EQ, computed, lit("tom-computed")));
        ConstraintResult result = validate(model(PATH, rule), new Target(), context());
        assertEquals(EvalOutcome.SATISFIED, result.outcome(), String.valueOf(result.diagnostics()));
    }

    @Test
    public void testEngineNavigatesUnionTaggedProperty() {
        // WI11 conformance row 37: navigation THROUGH a union-tagged prop (subTypeProp/type
        // oneOf) — the engine must resolve the property value via the same schema as the
        // scalar props, not just expose the tag at the schema layer
        Target target = new Target();
        target.setUnionValue("abc");
        ConstraintRule present = check(isPresent(valNav(valVar("$this"), prop("unionValue")),
                PresencePolicy.NOT_NULL));
        ConstraintResult ok = validate(model(PATH, present), target, context());
        assertEquals(EvalOutcome.SATISFIED, ok.outcome(), String.valueOf(ok.diagnostics()));

        ConstraintResult violated = validate(model(PATH, present), new Target(), context());
        assertEquals(EvalOutcome.VIOLATED, violated.outcome());
        assertEquals("unionValue", violated.diagnostics().get(0).dataPath().value());
    }

    @Test
    public void testUnresolvableSchemaIdFailsFastToUnknown() {
        ConstraintRule rule = check(isPresent(valNav(valVar("$this"), prop("name")),
                PresencePolicy.NOT_BLANK));
        ConstraintValidationContext noSchema = ConstraintValidationContext.builder()
                .propertyResolver(XMetaConstraintSchemas.forProps(loadMeta()))
                .build();
        ConstraintResult result = validate(model(PATH, rule), new Target(), noSchema);
        assertEquals(EvalOutcome.UNKNOWN, result.outcome());
        assertTrue(result.diagnostics().stream()
                .anyMatch(d -> d.code().equals("nop.constraint.schema.unresolved")));
    }
}
