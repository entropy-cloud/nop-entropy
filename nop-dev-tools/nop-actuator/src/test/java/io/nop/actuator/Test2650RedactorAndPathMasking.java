/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.security.ActuatorRedactor;
import io.nop.actuator.support.ActuatorPathHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2650 Phase 4 redaction and path-masking regressions (findings nop-actuator F-01/F-02),
 * unit level so they run without the autotest DB bootstrap:
 * - redactText must mask standalone secret value lines, colon-form keys, .env assignments and PEM bodies;
 * - maskResolvedPath must replace physical file:/jar: locations with <classpath>/<jar> placeholders
 *   unless nop.actuator.expose-resolved-path=true.
 */
public class Test2650RedactorAndPathMasking {
    private final ActuatorRedactor redactor = new ActuatorRedactor();

    @AfterEach
    public void clearConfig() {
        io.nop.core.unittest.BaseTestCase.clearTestConfig("nop.actuator.expose-resolved-path");
    }

    // ---- F-nop-actuator-01: redactText coverage ----

    @Test
    public void testStandaloneSecretValueLineIsMasked() {
        String text = "database:\n  username: app\n  password:\n    hunter2-secret-value\n";
        ActuatorRedactor.RedactionResult<String> result = redactor.redactText(text);
        assertFalse(result.getValue().contains("hunter2-secret-value"),
                "standalone value line under a secret key must be masked: " + result.getValue());
        assertTrue(result.getValue().contains("username: app"), "non-secret lines stay intact");
        assertTrue(result.getRedactedCount() > 0);
    }

    @Test
    public void testColonFormSecretKeyIsMasked() {
        String redacted = redactor.redactText("accessKey: AKIAIOSFOEXAMPLE99\nregion: us-east-1\n").getValue();
        assertFalse(redacted.contains("AKIAIOSFOEXAMPLE99"), "colon-form secret must be masked: " + redacted);
        assertTrue(redacted.contains("region: us-east-1"), "non-secret lines stay intact: " + redacted);
    }

    @Test
    public void testEnvFormAssignmentIsMasked() {
        String redacted = redactor.redactText("DB_PASSWORD=hunter2\nHOME=/home/app\n").getValue();
        assertFalse(redacted.contains("hunter2"), ".env secret assignment must be masked: " + redacted);
        assertTrue(redacted.contains("HOME=/home/app"));
    }

    @Test
    public void testPemBlockIsMasked() {
        String redacted = redactor.redactText(
                "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBg\n-----END PRIVATE KEY-----\n").getValue();
        assertFalse(redacted.contains("MIIEvQIBADANBg"), "PEM body must be masked: " + redacted);
    }

    @Test
    public void testXmlDegradeStillMasksSecretLines() {
        // redactXml degrades to redactText for unparseable input: the new line rules must apply
        // unparseable input degrades redactXml to the text rules
        String redacted = redactor.redactXml("accessKey: AKIAIOSFOEXAMPLE99").getValue();
        assertFalse(redacted.contains("AKIAIOSFOEXAMPLE99"), "degraded text redaction must mask: " + redacted);
    }

    // ---- F-nop-actuator-02: resolvedPath masking ----

    @Test
    public void testPhysicalClasspathPathIsPlaceheld() {
        String masked = ActuatorPathHelper.maskResolvedPath("file:/opt/app/classes/nop/core/x.xdef");
        assertEquals("<classpath>", masked);
    }

    @Test
    public void testPhysicalJarPathIsPlaceheld() {
        String masked = ActuatorPathHelper.maskResolvedPath("jar:file:/opt/app/lib/nop-core.jar!/nop/core/x.xdef");
        assertEquals("<jar>", masked);
    }

    @Test
    public void testLocationLineSuffixIsKept() {
        String masked = ActuatorPathHelper.maskResolvedPath("file:/opt/app/classes/demo/Beans.xml:12");
        assertEquals("<classpath>:12", masked);
    }

    @Test
    public void testVfsRelativeLocationPassesThrough() {
        String masked = ActuatorPathHelper.maskResolvedPath("/nop/demo/app.beans.xml:3");
        assertEquals("/nop/demo/app.beans.xml:3", masked);
    }

    @Test
    public void testNullAndEmptyPassThrough() {
        assertNull(ActuatorPathHelper.maskResolvedPath(null));
        assertEquals("", ActuatorPathHelper.maskResolvedPath(""));
    }

    @Test
    public void testExposeSwitchRestoresPhysicalPath() {
        try {
            io.nop.core.unittest.BaseTestCase.setTestConfig("nop.actuator.expose-resolved-path", true);
            String masked = ActuatorPathHelper.maskResolvedPath("file:/opt/app/classes/nop/core/x.xdef");
            assertEquals("file:/opt/app/classes/nop/core/x.xdef", masked);
        } finally {
            io.nop.core.unittest.BaseTestCase.clearTestConfig("nop.actuator.expose-resolved-path");
        }
    }
}
