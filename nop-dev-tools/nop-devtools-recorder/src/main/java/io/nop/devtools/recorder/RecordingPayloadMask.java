/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * JSON 载荷脱敏 helper（plan 2604 FT2.1）：按敏感键规则集递归掩码 Map/List 载荷，
 * 保留字段存在性（掩码值替代原值，结构与键集合不变）。与 {@code SENSITIVE_HEADERS}
 * 同族语义但作用于请求/响应体字段。不可序列化对象掩码为类型占位串（防御性）。
 */
public final class RecordingPayloadMask {
    private RecordingPayloadMask() {
    }

    /** JSON 体敏感字段键（小写全词匹配；与 SENSITIVE_HEADERS 语义同族）。 */
    public static final Set<String> SENSITIVE_FIELDS = Set.of(
            "password", "passwd", "secret", "token", "accesstoken", "refreshtoken",
            "credential", "credentials", "authorization", "apikey", "api_key", "privatekey");

    static final String MASK = "***";
    static final String OPACITY_PLACEHOLDER_PREFIX = "<non-serializable:";

    /** 递归掩码：Map 键匹配敏感集 → 值替换为掩码；List 逐项；其他值原样保留。 */
    public static Object mask(Object payload) {
        if (payload instanceof Map<?, ?> map)
            return maskMap(map);
        if (payload instanceof List<?> list)
            return maskList(list);
        return maskLeaf(payload);
    }

    private static Map<String, Object> maskMap(Map<?, ?> map) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object value = entry.getValue();
            if (isSensitiveKey(key)) {
                out.put(key, MASK);
            } else if (value instanceof Map<?, ?> nested) {
                out.put(key, maskMap(nested));
            } else if (value instanceof List<?> nested) {
                out.put(key, maskList(nested));
            } else {
                out.put(key, maskLeaf(value));
            }
        }
        return out;
    }

    private static List<Object> maskList(List<?> list) {
        List<Object> out = new java.util.ArrayList<>(list.size());
        for (Object item : list)
            out.add(mask(item));
        return out;
    }

    private static boolean isSensitiveKey(String key) {
        String normalized = key.toLowerCase().replace("-", "").replace("_", "");
        // 全词与组合键（accessToken / userPassword）统一按包含判定——录制载荷宁可多掩码
        for (String field : SENSITIVE_FIELDS) {
            if (normalized.contains(field))
                return true;
        }
        return false;
    }

    /** 叶子值：不可序列化对象（非基本/字符串/数字/时间类）以类型占位串替代。 */
    static Object maskLeaf(Object value) {
        if (value == null || value instanceof String || value instanceof Number
                || value instanceof Boolean || value instanceof java.util.Date)
            return value;
        return OPACITY_PLACEHOLDER_PREFIX + value.getClass().getSimpleName() + ">";
    }
}
