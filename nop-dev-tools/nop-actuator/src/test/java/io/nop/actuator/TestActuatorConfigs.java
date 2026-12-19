/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.api.core.config.IConfigReference;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Pins every module-level config key string and default value against design §4.5.
 */
public class TestActuatorConfigs {
    @Test
    public void testAllKeysAndDefaults() throws Exception {
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("nop.actuator.enabled", false);
        expected.put("nop.actuator.max-response-bytes", 1048576);
        expected.put("nop.actuator.default-page-size", 50);
        expected.put("nop.actuator.max-page-size", 200);
        expected.put("nop.actuator.max-model-bytes", 1048576);
        expected.put("nop.actuator.max-dump-bytes", 524288);
        expected.put("nop.actuator.max-vfs-depth", 3);
        expected.put("nop.actuator.max-vfs-entries", 1000);
        expected.put("nop.actuator.max-lineage-depth", 10);
        expected.put("nop.actuator.max-lineage-nodes", 200);
        expected.put("nop.actuator.max-config-value-length", 4096);
        expected.put("nop.actuator.max-sql-text-length", 2048);
        expected.put("nop.actuator.rate-limit.permits-per-second", 5);
        expected.put("nop.actuator.rate-limit.max-keys", 1000);
        expected.put("nop.actuator.redact.extra-name-tokens", "");
        expected.put("nop.actuator.endpoint.model.content-enabled", false);
        expected.put("nop.actuator.endpoint.beans.xml-enabled", false);
        expected.put("nop.actuator.endpoint.delta-overrides.content-enabled", false);

        Map<String, Object> actual = new LinkedHashMap<>();
        for (Field field : ActuatorConfigs.class.getFields()) {
            if (!IConfigReference.class.isAssignableFrom(field.getType()))
                continue;
            IConfigReference<?> ref = (IConfigReference<?>) field.get(null);
            assertNotNull(ref.getName(), "config key must not be null: " + field.getName());
            assertEquals(null, actual.put(ref.getName(), ref.getDefaultValue()),
                    "duplicate config key: " + ref.getName());
        }

        assertEquals(expected, actual);
    }

    @Test
    public void testEverythingDefaultsClosed() {
        assertFalse(ActuatorConfigs.CFG_ACTUATOR_ENABLED.getDefaultValue());
        assertFalse(ActuatorConfigs.CFG_ACTUATOR_MODEL_CONTENT_ENABLED.getDefaultValue());
        assertFalse(ActuatorConfigs.CFG_ACTUATOR_BEANS_XML_ENABLED.getDefaultValue());
        assertFalse(ActuatorConfigs.CFG_ACTUATOR_DELTA_OVERRIDES_CONTENT_ENABLED.getDefaultValue());
    }
}
