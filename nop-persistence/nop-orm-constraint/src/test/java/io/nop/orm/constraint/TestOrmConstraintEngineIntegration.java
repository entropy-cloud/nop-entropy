/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.orm.constraint;

import io.nop.constraint.core.ConstraintModelCompiler;
import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.constraint.core.engine.ConstraintEngine;
import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelDraft;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintModels;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.EvalOutcome;
import io.nop.constraint.model.PresencePolicy;
import io.nop.constraint.model.TypeRef;
import io.nop.constraint.model.ValueExpr;
import io.nop.orm.model.OrmEntityModel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.nop.constraint.model.ConstraintModelBuilder.check;
import static io.nop.constraint.model.ConstraintModelBuilder.compare;
import static io.nop.constraint.model.ConstraintModelBuilder.derived;
import static io.nop.constraint.model.ConstraintModelBuilder.isPresent;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static io.nop.constraint.model.ConstraintModelBuilder.prop;
import static io.nop.constraint.model.ConstraintModelBuilder.valNav;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI5 wiring proof on the ORM side: the ORM resolver is really consumed by the engine through
 * {@code ConstraintValidationContext.schemaResolver}/{@code propertyResolver} — alias navigation
 * and computed-property evaluation run end-to-end through {@code ConstraintEngine.validate}, and
 * the derived-property resolver contract is proven (declared definition wins, resolver-only
 * attribute falls back to the resolver).
 */
public class TestOrmConstraintEngineIntegration {

    private static final String SCHEMA_ID = "test.Wi5OrmTarget";

    private static OrmEntityModel entityModel() {
        return OrmTestModels.entityModel();
    }

    private static OrmTestModels.FakeEntity entity(String name) {
        OrmTestModels.FakeEntity entity = new OrmTestModels.FakeEntity();
        entity.props.put("name", name);
        return entity;
    }

    private static ConstraintValidationContext context() {
        OrmEntityModel model = entityModel();
        return ConstraintValidationContext.builder()
                .schemaResolver(id -> SCHEMA_ID.equals(id) ? OrmConstraintSchema.of(model) : null)
                .propertyResolver(OrmPropertyResolver.of(model))
                .build();
    }

    private static ConstraintModel model(String schemaId, ConstraintRule rootRule) {
        ConstraintModelDraft draft = new ConstraintModelDraft();
        draft.setTargetType(SCHEMA_ID);
        draft.setSchema(schemaId);
        draft.setRootRule(rootRule);
        return new ConstraintModelCompiler().compile(draft);
    }

    private static ConstraintResult validate(ConstraintModel model, Object value,
                                             ConstraintValidationContext ctx) {
        return ConstraintEngine.validate(value, model, ctx);
    }

    @Test
    public void testEngineNavigatesAliasProperty() {
        ConstraintRule rule = check(
                isPresent(valNav(valVar("$this"), prop("userName")), PresencePolicy.NOT_BLANK));
        ConstraintResult result = validate(model(SCHEMA_ID, rule), entity("tom"), context());
        assertEquals(EvalOutcome.SATISFIED, result.outcome(), String.valueOf(result.diagnostics()));
    }

    @Test
    public void testEngineEvaluatesComputedProperty() {
        ValueExpr computed = derived("displayName");
        ConstraintRule rule = check(compare(CompareOp.EQ, computed, lit("orm-computed:tom")));
        ConstraintResult result = validate(model(SCHEMA_ID, rule), entity("tom"), context());
        assertEquals(EvalOutcome.SATISFIED, result.outcome(), String.valueOf(result.diagnostics()));
    }

    @Test
    public void testDeclaredDerivedPropertyWinsOverResolver() {
        // the same name exists both declared and resolver-computable: the declaration wins
        ValueExpr declared = derived("displayName");
        ConstraintRule rule = check(compare(CompareOp.EQ, declared, lit("declared-wins")));

        ConstraintModelDraft draft = new ConstraintModelDraft();
        draft.setTargetType(SCHEMA_ID);
        draft.setSchema(SCHEMA_ID);
        draft.setRootRule(rule);
        draft.addDerivedProperty(ConstraintModelBuilder.derivedProperty("displayName",
                TypeRef.DYNAMIC, TypeRef.DYNAMIC, ConstraintModelBuilder.lit("declared-wins"),
                List.of(), false));
        ConstraintModel compiled = ConstraintModels.asCanonical(draft);

        ConstraintResult result = validate(compiled, entity("tom"), context());
        assertEquals(EvalOutcome.SATISFIED, result.outcome(), String.valueOf(result.diagnostics()));
    }

    @Test
    public void testResolverOnlyComputedAttributeFallsBack() {
        // a name with no declared definition and no entity property resolves to Missing, and a
        // comparison against Missing/absent degrades to UNKNOWN (never a fake false)
        ValueExpr unknownDerived = derived("noDeclaredNoResolver");
        ConstraintRule rule = check(compare(CompareOp.EQ, unknownDerived, lit("x")));
        ConstraintResult result = validate(model(SCHEMA_ID, rule), entity("tom"), context());
        assertEquals(EvalOutcome.UNKNOWN, result.outcome());
    }

    @Test
    public void testUnresolvableSchemaIdFailsFastToUnknown() {
        ConstraintRule rule = check(
                isPresent(valNav(valVar("$this"), prop("name")), PresencePolicy.NOT_BLANK));
        ConstraintValidationContext noSchema = ConstraintValidationContext.builder()
                .propertyResolver(OrmPropertyResolver.of(entityModel()))
                .build();
        ConstraintResult result = validate(model(SCHEMA_ID, rule), entity("tom"), noSchema);
        assertEquals(EvalOutcome.UNKNOWN, result.outcome());
        assertTrue(result.diagnostics().stream()
                .anyMatch(d -> d.code().equals("nop.constraint.schema.unresolved")));
    }
}
