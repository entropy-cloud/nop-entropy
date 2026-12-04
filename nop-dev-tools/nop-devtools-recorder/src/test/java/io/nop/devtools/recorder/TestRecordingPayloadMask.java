/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JSON 载荷脱敏（plan 2604 FT2.1）：敏感键掩码保留结构、嵌套递归、组合键包含判定、
 * 不可序列化叶子占位、非敏感值原样保留。
 */
class TestRecordingPayloadMask {

    @Test
    void sensitiveKeysMaskedButStructureKept() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("userName", "u1");
        payload.put("password", "p-raw");
        payload.put("accessToken", "tk-raw");
        payload.put("api_key", "k-raw");
        payload.put("age", 20);

        Map<String, Object> masked = (Map<String, Object>) RecordingPayloadMask.mask(payload);
        assertEquals("u1", masked.get("userName"), "非敏感字段原样保留");
        assertEquals(20, masked.get("age"));
        assertEquals("***", masked.get("password"), "敏感字段值必须被掩码");
        assertEquals("***", masked.get("accessToken"), "组合驼峰键也掩码");
        assertEquals("***", masked.get("api_key"));
        assertTrue(masked.containsKey("password"), "字段存在性必须保留");
    }

    @Test
    void nestedMapsAndListsRecursed() {
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("secret", "s-raw");
        inner.put("note", "ok");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("rows", List.of(Map.of("token", "t-raw", "id", 1), inner));
        payload.put("meta", Map.of("pageSize", 10));

        Map<String, Object> masked = (Map<String, Object>) RecordingPayloadMask.mask(payload);
        List<?> rows = (List<?>) masked.get("rows");
        Map<?, ?> row0 = (Map<?, ?>) rows.get(0);
        assertEquals("***", row0.get("token"));
        assertEquals(1, row0.get("id"));
        Map<?, ?> row1 = (Map<?, ?>) rows.get(1);
        assertEquals("***", row1.get("secret"));
        assertEquals("ok", row1.get("note"));
        assertEquals(10, ((Map<?, ?>) masked.get("meta")).get("pageSize"));
    }

    @Test
    void nonSerializableLeafReplacedWithTypePlaceholder() {
        Object opaque = new Object();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("blob", opaque);
        payload.put("flag", Boolean.TRUE);
        payload.put("nothing", null);

        Map<String, Object> masked = (Map<String, Object>) RecordingPayloadMask.mask(payload);
        String placeholder = String.valueOf(masked.get("blob"));
        assertTrue(placeholder.startsWith(RecordingPayloadMask.OPACITY_PLACEHOLDER_PREFIX),
                "不可序列化叶子以类型占位串替代, got " + placeholder);
        assertEquals(Boolean.TRUE, masked.get("flag"));
        assertNull(masked.get("nothing"));
    }

    @Test
    void scalarAndListTopLevelPassThrough() {
        assertEquals("text", RecordingPayloadMask.mask("text"));
        assertEquals(42, RecordingPayloadMask.mask(42));
        List<?> maskedList = (List<?>) RecordingPayloadMask.mask(List.of("a", Map.of("password", "x")));
        assertEquals("a", maskedList.get(0));
        assertEquals("***", ((Map<?, ?>) maskedList.get(1)).get("password"));
    }
}
