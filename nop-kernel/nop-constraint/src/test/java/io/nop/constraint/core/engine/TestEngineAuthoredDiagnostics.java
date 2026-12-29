/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.model.ConstraintDiagnostic;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.ConstraintSeverity;
import org.junit.jupiter.api.Test;

import static io.nop.constraint.core.engine.EngineTestSupport.context;
import static io.nop.constraint.core.engine.EngineTestSupport.model;
import static io.nop.constraint.core.engine.EngineTestSupport.run;
import static io.nop.constraint.model.ConstraintModelBuilder.boolLit;
import static io.nop.constraint.model.ConstraintModelBuilder.check;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Engine consumption of authored check metadata (roadmap WI13, plan 2705): a check that declares
 * code/message/severity/constraintId carries them on its violation diagnostic (messageKey falls
 * back to the authored code when only a code is declared); a check without any authored value
 * keeps the current fallback: {@code nop.constraint.check}, ERROR severity, null constraintId.
 */
public class TestEngineAuthoredDiagnostics {

    @Test
    public void testAuthoredMetadataOnViolation() {
        ConstraintRule.Check rule = check(boolLit(false), "c1", "authored.code", "authored.msg",
                ConstraintSeverity.WARN);
        ConstraintResult result = ConstraintEngine.validate(null, model(rule), context());

        assertEquals(1, result.diagnostics().size());
        ConstraintDiagnostic diagnostic = result.diagnostics().get(0);
        assertEquals("authored.code", diagnostic.code());
        assertEquals("authored.msg", diagnostic.messageKey());
        assertEquals(ConstraintSeverity.WARN, diagnostic.severity());
        assertEquals("c1", diagnostic.constraintId());
    }

    @Test
    public void testAuthoredCodeUsedAsMessageKeyWhenMessageMissing() {
        ConstraintRule.Check rule = check(boolLit(false), null, "authored.only", null,
                ConstraintSeverity.INFO);
        ConstraintResult result = ConstraintEngine.validate(null, model(rule), context());

        assertEquals(1, result.diagnostics().size());
        assertEquals("authored.only", result.diagnostics().get(0).code());
        assertEquals("authored.only", result.diagnostics().get(0).messageKey());
        assertEquals(ConstraintSeverity.INFO, result.diagnostics().get(0).severity());
        assertNull(result.diagnostics().get(0).constraintId());
    }

    @Test
    public void testUndeclaredKeepsFallbackBehavior() {
        ConstraintResult result = run(check(boolLit(false)), null);

        assertEquals(1, result.diagnostics().size());
        ConstraintDiagnostic diagnostic = result.diagnostics().get(0);
        assertEquals("nop.constraint.check", diagnostic.code());
        // current behavior: the fixed English message doubles as the messageKey template
        assertEquals("Check predicate is violated", diagnostic.messageKey());
        assertEquals(ConstraintSeverity.ERROR, diagnostic.severity());
        assertNull(diagnostic.constraintId());
    }
}
