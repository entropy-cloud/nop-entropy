/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.api.core.util.SourceLocation;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.resource.ResourceHelper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the module identity metadata: the VFS marker, app.module.yaml contents and
 * the module id derived from the standard resource path.
 */
public class TestActuatorModuleMetadata {
    private static final String MODULE_MARKER = "_vfs/nop/actuator/_module";
    private static final String MODULE_CONFIG = "_vfs/nop/actuator/app.module.yaml";

    @Test
    public void testModuleMarkerIsZeroBytes() throws Exception {
        try (InputStream in = getResource(MODULE_MARKER)) {
            assertNotNull(in, "module marker must exist on the classpath: " + MODULE_MARKER);
            assertEquals(0, in.readAllBytes().length, "module marker must be a zero-byte file");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testAppModuleYaml() throws Exception {
        String text = readText(MODULE_CONFIG);
        Map<String, Object> config = (Map<String, Object>) JsonTool.parseYaml(
                SourceLocation.fromPath(MODULE_CONFIG), text);

        assertEquals("2.0", config.get("version"));
        assertEquals("Nop Actuator", config.get("displayName"));
        assertNotNull(config.get("description"), "description must be declared");
        assertFalse(String.valueOf(config.get("description")).isEmpty(), "description must not be empty");
    }

    @Test
    public void testModuleIdDerivedFromPath() {
        assertEquals("nop-actuator", ResourceHelper.getModuleName("/nop/actuator/_module"));
        assertEquals("nop/actuator", ResourceHelper.getModuleIdFromModuleName("nop-actuator"));
        assertTrue(ResourceHelper.getModuleName("/nop/actuator/_module").startsWith("nop-"));
    }

    private InputStream getResource(String path) {
        return getClass().getClassLoader().getResourceAsStream(path);
    }

    private String readText(String path) throws Exception {
        try (InputStream in = getResource(path)) {
            assertNotNull(in, "resource must exist on the classpath: " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
