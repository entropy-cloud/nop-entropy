/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.collect;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2650 Phase 4 (findings nop-actuator F-01): the model endpoint content gate must be a
 * whitelist — registered model types and plain-text docs only — and must explicitly refuse
 * configuration/secret shapes. Pure-function matrix over {@link ActuatorModelCollector#contentAllowed}
 * (no core/VFS bootstrap needed; the endpoint wiring is covered by Test2650ActuatorExposure).
 */
public class Test2650ModelContentWhitelist {

    private static boolean allowed(String path) {
        return ActuatorModelCollector.contentAllowed(path, null);
    }

    @Test
    public void testConfigYamlIsRefused() {
        assertFalse(allowed("/nop/actuator/app.module.yaml"));
        assertFalse(allowed("/application.yaml"));
        assertFalse(allowed("/nop/bootstrap.yml"));
        assertFalse(allowed("/nop/config/settings.properties"));
    }

    @Test
    public void testBeansXmlIsRefused() {
        assertFalse(allowed("/nop/orm/beans/nop-orm-datasource.beans.xml"));
        assertFalse(allowed("/nop/actuator/beans/test-actuator.beans.xml"));
    }

    @Test
    public void testSecretSuffixesAreRefused() {
        assertFalse(allowed("/nop/test/server.pem"));
        assertFalse(allowed("/nop/test/server.key"));
        assertFalse(allowed("/nop/test/keystore.p12"));
        assertFalse(allowed("/nop/test/keystore.jks"));
        assertFalse(allowed("/.env"));
        assertFalse(allowed("/nop/test/app.env"));
    }

    @Test
    public void testApplicationBootstrapPrefixesAreRefused() {
        assertFalse(allowed("/nop/test/application.conf"));
        assertFalse(allowed("/nop/test/bootstrap.custom"));
        assertFalse(allowed("/nop/test/nop-config.anything"));
    }

    @Test
    public void testPlainTextDocsStayAllowed() {
        assertTrue(allowed("/nop/actuator/test/long-text.txt"));
        assertTrue(allowed("/nop/README.md"));
        assertTrue(allowed("/nop/docs/notes.log"));
    }

    @Test
    public void testRegisteredModelTypeStaysAllowed() {
        io.nop.core.resource.component.ComponentModelConfig config =
                new io.nop.core.resource.component.ComponentModelConfig().modelType("xmeta");
        assertTrue(ActuatorModelCollector.contentAllowed("/nop/schema/test.xmeta", config),
                "registered model types are allowed regardless of suffix matrix");
        assertTrue(ActuatorModelCollector.contentAllowed("/nop/test/blob.bin", config),
                "registered model type wins even over unknown suffixes");
    }

    @Test
    public void testUnknownNonModelSuffixIsRefused() {
        assertFalse(allowed("/nop/test/blob.bin"));
        assertFalse(allowed("/nop/test/data.zip"));
    }
}
