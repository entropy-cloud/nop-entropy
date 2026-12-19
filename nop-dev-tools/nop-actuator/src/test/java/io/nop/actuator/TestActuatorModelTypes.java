/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.model.NopActuatorContent;
import io.nop.actuator.model.NopActuatorErrorInfo;
import io.nop.actuator.model.NopActuatorLayerRef;
import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.api.core.annotations.data.DataBean;
import io.nop.core.lang.json.JsonTool;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the four shared envelope types against design §6.4: top-level @DataBean, lowerCamelCase field names,
 * exact field types, non-null list defaults and stable JSON round-trip.
 */
public class TestActuatorModelTypes {
    @Test
    public void testAllTypesAreTopLevelDataBeans() {
        for (Class<?> type : List.of(NopActuatorLayerRef.class, NopActuatorResultMeta.class,
                NopActuatorErrorInfo.class, NopActuatorContent.class)) {
            assertNotNull(type.getAnnotation(DataBean.class), "missing @DataBean: " + type.getName());
            assertNull(type.getEnclosingClass(), "type must be top-level: " + type.getName());
            assertTrue(type.getName().substring(type.getPackageName().length() + 1).startsWith("NopActuator"),
                    "type name must use the NopActuator prefix: " + type.getName());
            assertFalse(Modifier.isAbstract(type.getModifiers()));
        }
    }

    @Test
    public void testFieldNamesAndTypes() {
        Map<String, Class<?>> layerRef = fields(NopActuatorLayerRef.class);
        assertEquals(Map.of("kind", String.class, "id", String.class), layerRef);

        Map<String, Class<?>> meta = fields(NopActuatorResultMeta.class);
        Map<String, Class<?>> expectedMeta = new LinkedHashMap<>();
        expectedMeta.put("endpoint", String.class);
        expectedMeta.put("generatedAt", long.class);
        expectedMeta.put("truncated", boolean.class);
        expectedMeta.put("nextCursor", String.class);
        expectedMeta.put("warnings", List.class);
        expectedMeta.put("redactedCount", int.class);
        assertEquals(expectedMeta, meta);
        assertEquals(boolean.class, getterReturnType(NopActuatorResultMeta.class, "isTruncated"));
        assertEquals(int.class, getterReturnType(NopActuatorResultMeta.class, "getRedactedCount"));

        Map<String, Class<?>> errorInfo = fields(NopActuatorErrorInfo.class);
        assertEquals(Map.of("code", String.class, "message", String.class), errorInfo);

        Map<String, Class<?>> content = fields(NopActuatorContent.class);
        Map<String, Class<?>> expectedContent = new LinkedHashMap<>();
        expectedContent.put("view", String.class);
        expectedContent.put("format", String.class);
        expectedContent.put("text", String.class);
        expectedContent.put("bytes", int.class);
        expectedContent.put("truncated", boolean.class);
        expectedContent.put("redactedCount", int.class);
        expectedContent.put("redactionMode", String.class);
        expectedContent.put("omittedReason", String.class);
        assertEquals(expectedContent, content);
    }

    @Test
    public void testDefaults() {
        NopActuatorResultMeta meta = new NopActuatorResultMeta();
        assertNotNull(meta.getWarnings(), "warnings must default to an empty list, never null");
        assertTrue(meta.getWarnings().isEmpty());
        assertEquals(0, meta.getRedactedCount());
        assertFalse(meta.isTruncated());
        assertNull(meta.getNextCursor());

        meta.setWarnings(null);
        assertNotNull(meta.getWarnings(), "warnings must never become null");

        NopActuatorContent content = new NopActuatorContent();
        assertNull(content.getText());
        assertNull(content.getOmittedReason());
        assertEquals(0, content.getBytes());
    }

    @Test
    public void testJsonRoundTripKeepsLowerCamelCase() {
        NopActuatorResultMeta meta = new NopActuatorResultMeta();
        meta.setEndpoint("models");
        meta.setGeneratedAt(1760000000000L);
        meta.setTruncated(true);
        meta.setNextCursor("cursor-1");
        meta.getWarnings().add("limit-clamped");
        meta.getWarnings().add("args-truncated");
        meta.setRedactedCount(3);

        String json = JsonTool.serialize(meta, true);
        assertTrue(json.contains("\"generatedAt\""));
        assertTrue(json.contains("\"nextCursor\""));
        assertTrue(json.contains("\"redactedCount\""));
        assertFalse(json.contains("generated_at"));
        assertFalse(json.contains("next_cursor"));

        NopActuatorResultMeta copy = JsonTool.parseBeanFromText(json, NopActuatorResultMeta.class);
        assertEquals("models", copy.getEndpoint());
        assertEquals(1760000000000L, copy.getGeneratedAt());
        assertTrue(copy.isTruncated());
        assertEquals("cursor-1", copy.getNextCursor());
        assertEquals(List.of("limit-clamped", "args-truncated"), copy.getWarnings());
        assertEquals(3, copy.getRedactedCount());

        NopActuatorContent content = new NopActuatorContent();
        content.setView("json");
        content.setFormat("application/json");
        content.setText("{\"a\":1}");
        content.setBytes(7);
        content.setTruncated(true);
        content.setRedactedCount(2);
        content.setRedactionMode("structured");
        content.setOmittedReason("budget-exhausted");

        NopActuatorContent contentCopy = JsonTool.parseBeanFromText(JsonTool.serialize(content, true),
                NopActuatorContent.class);
        assertEquals("json", contentCopy.getView());
        assertEquals("application/json", contentCopy.getFormat());
        assertEquals("{\"a\":1}", contentCopy.getText());
        assertEquals(7, contentCopy.getBytes());
        assertTrue(contentCopy.isTruncated());
        assertEquals(2, contentCopy.getRedactedCount());
        assertEquals("structured", contentCopy.getRedactionMode());
        assertEquals("budget-exhausted", contentCopy.getOmittedReason());

        NopActuatorLayerRef layerRef = new NopActuatorLayerRef("delta", "app");
        NopActuatorLayerRef layerRefCopy = JsonTool.parseBeanFromText(JsonTool.serialize(layerRef, true),
                NopActuatorLayerRef.class);
        assertEquals("delta", layerRefCopy.getKind());
        assertEquals("app", layerRefCopy.getId());

        NopActuatorErrorInfo errorInfo = new NopActuatorErrorInfo("nop.err.actuator.read-failed", "read failed");
        NopActuatorErrorInfo errorInfoCopy = JsonTool.parseBeanFromText(JsonTool.serialize(errorInfo, true),
                NopActuatorErrorInfo.class);
        assertEquals("nop.err.actuator.read-failed", errorInfoCopy.getCode());
        assertEquals("read failed", errorInfoCopy.getMessage());
    }

    private Map<String, Class<?>> fields(Class<?> type) {
        Map<String, Class<?>> ret = new LinkedHashMap<>();
        for (Field field : type.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()))
                continue;
            assertTrue(field.getName().matches("[a-z][A-Za-z0-9]*"),
                    "field name must be lowerCamelCase: " + field.getName());
            ret.put(field.getName(), field.getType());
        }
        return ret;
    }

    private Class<?> getterReturnType(Class<?> type, String getterName) {
        try {
            return type.getMethod(getterName).getReturnType();
        } catch (NoSuchMethodException e) {
            throw new AssertionError("missing getter " + getterName + " on " + type.getName(), e);
        }
    }
}
