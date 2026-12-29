/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.ConstraintSeverity;
import io.nop.constraint.model.dsl.ConstraintDslModel;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.core.unittest.BaseTestCase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Authored metadata transfer (roadmap WI13, plan 2705): check-level attributes override the
 * enclosing rule node's declarations; undeclared attributes inherit per-attribute from the nearest
 * enclosing rule node that declares them (innermost-out). The constraint-set level has no authored
 * metadata surface, so the chain ends at the rule node. An unknown severity value is a compile
 * error, never a silent fallback.
 */
public class TestCheckAuthoredMetadata extends BaseTestCase {

    private final ConstraintModelCompiler compiler = new ConstraintModelCompiler();

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    private ConstraintModel compileResource(String path) {
        return compiler.compile((ConstraintDslModel) ResourceComponentManager.instance()
                .loadComponentModel(path));
    }

    private static ConstraintRule.Check checkAt(ConstraintRule rule, int index) {
        ConstraintRule.AllOf allOf = (ConstraintRule.AllOf) rule;
        return (ConstraintRule.Check) allOf.rules().get(index);
    }

    @Test
    public void testRuleOnlyInheritance() {
        ConstraintModel model = compileResource(
                "/nop/constraint/test/authored-metadata.constraint.xml");
        ConstraintRule.Check check = (ConstraintRule.Check) model.constraintSets().get(0)
                .rules().get(0);
        assertEquals("ruleOnly", check.constraintId());
        assertEquals("rule.code", check.code());
        assertEquals("rule.msg", check.messageKey());
        assertEquals(ConstraintSeverity.WARN, check.severity());
    }

    @Test
    public void testCheckOnlyAttributes() {
        ConstraintModel model = compileResource(
                "/nop/constraint/test/authored-metadata.constraint.xml");
        ConstraintRule.Check check = checkAt(model.rootRule(), 0);
        assertEquals("checkOnly", check.constraintId());
        assertEquals("check.code", check.code());
        assertEquals("check.msg", check.messageKey());
        assertEquals(ConstraintSeverity.INFO, check.severity());
    }

    @Test
    public void testCheckLevelOverridesRuleLevelPerAttribute() {
        ConstraintModel model = compileResource(
                "/nop/constraint/test/authored-metadata.constraint.xml");
        ConstraintRule.Not not = (ConstraintRule.Not) ((ConstraintRule.AllOf) model.rootRule())
                .rules().get(1);
        ConstraintRule.Check check = (ConstraintRule.Check) not.rule();
        // code is overridden at check level; id/message/severity are inherited from the not node.
        assertEquals("bothNode", check.constraintId());
        assertEquals("check.code", check.code());
        assertEquals("rule.msg", check.messageKey());
        assertEquals(ConstraintSeverity.WARN, check.severity());
    }

    @Test
    public void testNeitherStaysUntouched() {
        ConstraintModel model = compileResource(
                "/nop/constraint/test/authored-metadata.constraint.xml");
        ConstraintRule.Check check = checkAt(model.rootRule(), 2);
        // no code/message/severity declared anywhere in the chain; only the enclosing constraint
        // node's id is inherited per the pinned rule-level inheritance.
        assertEquals("orderValid", check.constraintId());
        assertNull(check.code());
        assertNull(check.messageKey());
        assertNull(check.severity());
    }

    @Test
    public void testUnknownSeverityIsCompileError() {
        ConstraintDslModel dsl = (ConstraintDslModel) ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/neg-severity.constraint.xml");
        List<ConstraintCompileError> errors = compiler.collectErrors(dsl);
        assertFalse(errors.isEmpty(), "an unknown severity value must be a compile error");
        assertTrue(errors.stream()
                .anyMatch(e -> ConstraintCompileError.AUTHORED_METADATA_ILLEGAL.equals(e.getCode())),
                () -> "expected AUTHORED_METADATA_ILLEGAL, got " + errors);
    }
}
