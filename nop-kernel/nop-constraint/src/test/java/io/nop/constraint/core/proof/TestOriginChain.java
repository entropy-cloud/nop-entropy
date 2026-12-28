/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.core.ConstraintModelCompiler;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.TypeRef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static io.nop.constraint.model.ConstraintModelBuilder.boolLit;
import static io.nop.constraint.model.ConstraintModelBuilder.check;
import static io.nop.constraint.model.ConstraintModelBuilder.collectionCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.isNull;
import static io.nop.constraint.model.ConstraintModelBuilder.prop;
import static io.nop.constraint.model.ConstraintModelBuilder.quantifier;
import static io.nop.constraint.model.ConstraintModelBuilder.ref;
import static io.nop.constraint.model.ConstraintModelBuilder.sizeSpec;
import static io.nop.constraint.model.ConstraintModelBuilder.valNav;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static io.nop.constraint.model.ConstraintModelBuilder.whenRule;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI8 origin-chain contract: Ref definition/use pairing through {@code parent}, GENERATED on
 * lowerer-synthesized wrappers, COLLECTION_CHECK on collection checks, QUANTIFIER on quantifier
 * expressions, and PROJECTION reserved-unused in v1.
 */
public class TestOriginChain {

    /**
     * A model whose root rule is a Ref to set {@code s} and whose guard uses {@code isNull}.
     */
    private static ConstraintModel compileRefModel() {
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.addConstraintSet("s", TypeRef.of("test.Object"), Map.of(),
                List.of(check(boolLit(true))));
        builder.rootRule(ref("s", Map.of()));
        return new ConstraintModelCompiler().compile(builder.build());
    }

    @Test
    public void testRefUseSiteLinksDefinitionOriginThroughParent() {
        ConstraintModel model = compileRefModel();
        ConstraintRule useSite = model.rootRule();
        Origin useOrigin = model.traceIndex().originOf(useSite);
        assertNotNull(useOrigin);
        assertEquals(OriginRole.REF_USE, useOrigin.role());
        Origin definition = useOrigin.parent();
        assertNotNull(definition);
        assertEquals(OriginRole.REF_DEFINITION, definition.role());
        assertEquals("set:s", definition.nodeId());
        assertNull(definition.parent());
        // the definition entry itself is registered on the set node
        assertEquals(definition, model.traceIndex().originOf(model.constraintSets().get(0)));
    }

    @Test
    public void testCollectionCheckRoleIsRecorded() {
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.rootRule(collectionCheck(sizeSpec(1, 5)));
        ConstraintModel model = new ConstraintModelCompiler().compile(builder.build());
        Origin origin = model.traceIndex().originOf(model.rootRule());
        assertNotNull(origin);
        assertEquals(OriginRole.COLLECTION_CHECK, origin.role());
        assertTrue(origin.nodeId().startsWith("root"));
    }

    @Test
    public void testQuantifierRoleIsRecorded() {
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.rootRule(check(quantifier(io.nop.constraint.model.QuantifierKind.ALL,
                io.nop.constraint.model.ConstraintModelBuilder.listLiteral(
                        io.nop.constraint.model.ConstraintModelBuilder.lit(1)),
                "e", TypeRef.of("String"), boolLit(true))));
        ConstraintModel model = new ConstraintModelCompiler().compile(builder.build());
        Origin rootOrigin = model.traceIndex().originOf(model.rootRule());
        assertNotNull(rootOrigin);
        // the quantifier expression inside the root check is traced with the QUANTIFIER role
        Origin quantifierOrigin = model.traceIndex().originOf(
                ((ConstraintRule.Check) model.rootRule()).expr());
        assertNotNull(quantifierOrigin);
        assertEquals(OriginRole.QUANTIFIER, quantifierOrigin.role());
        assertEquals(rootOrigin, quantifierOrigin.parent());
    }

    @Test
    public void testGeneratedRoleOnLowererSynthesizedWrapper() {
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("test.Object");
        io.nop.constraint.model.BoolExpr guard = isNull(valNav(valVar("$this"), prop("name")));
        builder.rootRule(whenRule(guard, check(boolLit(true))));
        ConstraintModel model = new ConstraintModelCompiler().compile(builder.build());
        // the authored guard is traced with the GUARD role
        Origin guardOrigin = model.traceIndex().originOf(guard);
        assertNotNull(guardOrigin);
        assertEquals(OriginRole.GUARD, guardOrigin.role());
        // the lowerer synthesizes Not(NotNull) for IsNull with no authored counterpart: GENERATED,
        // chained to the authored guard node
        ConstraintObligationLowerer lowerer = new ConstraintObligationLowerer(model);
        LoweringResult traced = ProofTracer.trace(lowerer.lower(guard), guard, model.traceIndex());
        ConstraintObligation obligation = ((LoweringResult.Obligations) traced).obligations().get(0);
        assertTrue(obligation instanceof Traced);
        assertNotNull(obligation.origin());
        assertEquals(OriginRole.GENERATED, obligation.origin().role());
        assertEquals(guardOrigin, obligation.origin().parent());
        assertNotNull(obligation.obligationId());
    }

    @Test
    public void testProjectionRoleIsReservedAndUnusedInV1() {
        // the enum value exists (shape frozen for WI9) ...
        assertEquals(11, OriginRole.values().length);
        assertEquals(OriginRole.PROJECTION, OriginRole.valueOf("PROJECTION"));
        // ... but no v1 trace entry carries it
        for (ConstraintModel model : List.of(compileRefModel())) {
            for (String id : model.traceIndex().obligationIds()) {
                io.nop.constraint.core.proof.TraceIndex index = model.traceIndex();
                assertFalse(index.originOf(nodeWithId(model, id)).role() == OriginRole.PROJECTION);
            }
        }
    }

    @Test
    public void testRootObligationCarriesCompilerAssignedId() {
        // full chain compiler -> obligation IR: the traced root obligation carries the stable id
        ConstraintModel model = compileRefModel();
        ConstraintObligationLowerer lowerer = new ConstraintObligationLowerer(model);
        LoweringResult traced = ProofTracer.trace(lowerer.lowerRoot(), model.rootRule(),
                model.traceIndex());
        ConstraintObligation obligation = ((LoweringResult.Obligations) traced).obligations().get(0);
        assertTrue(obligation instanceof Traced);
        assertEquals("root", obligation.obligationId());
        assertEquals(OriginRole.REF_USE, obligation.origin().role());
    }

    /**
     * Resolves a traced node back from its id by walking the canonical model's traced nodes.
     */
    private static Object nodeWithId(ConstraintModel model, String id) {
        io.nop.constraint.core.proof.TraceIndex index = model.traceIndex();
        Object node = model.rootRule();
        if (id.equals(index.obligationIdOf(node)))
            return node;
        node = model.constraintSets().get(0);
        if (id.equals(index.obligationIdOf(node)))
            return node;
        for (ConstraintRule rule : model.constraintSets().get(0).rules())
            if (id.equals(index.obligationIdOf(rule)))
                return rule;
        throw new IllegalStateException("No traced model node found for id: " + id);
    }
}
