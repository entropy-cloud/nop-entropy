/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.intercept;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 帧载荷快照守卫（plan 2597 Phase 1，B1 裁定配套）：把业务对象复制为帧安全的显示
 * 快照——深度与字符串长度上限配置化，超限节点以 {@code {"_devtoolsTruncated": true}}
 * 占位（截断标记内嵌于快照值内部，不触碰 M0 intercept-frame schema 的 payload
 * additionalProperties:false 约束）。快照构造纯函数化：不修改原对象。
 */
public final class ValueSnapshotGuard {
    public static final String TRUNCATED_MARKER_KEY = "_devtoolsTruncated";

    private final int maxDepth;
    private final int maxStringChars;
    private final int maxCollectionEntries;

    public ValueSnapshotGuard(int maxDepth, int maxStringChars, int maxCollectionEntries) {
        this.maxDepth = Math.max(1, maxDepth);
        this.maxStringChars = Math.max(16, maxStringChars);
        this.maxCollectionEntries = Math.max(1, maxCollectionEntries);
    }

    /** 深度截断 / 字符串截断 / 集合截断是否发生过。 */
    public boolean isTruncated(Object value) {
        return findTruncatedMarker(value, 0, new java.util.IdentityHashMap<>());
    }

    public Object snapshot(Object value) {
        return copy(value, 0, new IdentityHolder());
    }

    private final class IdentityHolder {
        final java.util.IdentityHashMap<Object, Object> seen = new java.util.IdentityHashMap<>();
    }

    private Object copy(Object value, int depth, IdentityHolder seen) {
        if (value == null)
            return null;
        if (depth >= maxDepth)
            return truncatedMarker();
        if (value instanceof String s)
            return truncateString(s);
        if (value instanceof Number || value instanceof Boolean || value instanceof java.util.Date
                || value instanceof java.time.temporal.Temporal)
            return value;
        if (seen.seen.put(value, value) != null)
            return truncatedMarker(); // 循环引用 / 重复引用：以截断占位终结
        try {
            if (value instanceof Map<?, ?> map)
                return copyMap(map, depth, seen);
            if (value instanceof Collection<?> coll)
                return copyCollection(coll, depth, seen);
            if (value.getClass().isArray())
                return copyCollection(java.util.Arrays.asList((Object[]) value), depth, seen);
            return String.valueOf(value); // 其余类型走 toString 展示面
        } finally {
            seen.seen.remove(value);
        }
    }

    private Object copyMap(Map<?, ?> map, int depth, IdentityHolder seen) {
        Map<String, Object> out = new LinkedHashMap<>();
        int count = 0;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (count >= maxCollectionEntries) {
                out.put(TRUNCATED_MARKER_KEY + "Entries", true);
                break;
            }
            count++;
            out.put(String.valueOf(entry.getKey()), copy(entry.getValue(), depth + 1, seen));
        }
        return out;
    }

    private Object copyCollection(Collection<?> coll, int depth, IdentityHolder seen) {
        java.util.List<Object> out = new ArrayList<>();
        int count = 0;
        for (Object item : coll) {
            if (count >= maxCollectionEntries) {
                out.add(truncatedMarker());
                break;
            }
            count++;
            out.add(copy(item, depth + 1, seen));
        }
        return out;
    }

    private Object truncateString(String s) {
        if (s.length() <= maxStringChars)
            return s;
        return s.substring(0, maxStringChars) + "…";
    }

    private static Map<String, Object> truncatedMarker() {
        Map<String, Object> marker = new LinkedHashMap<>();
        marker.put(TRUNCATED_MARKER_KEY, true);
        return marker;
    }

    private boolean findTruncatedMarker(Object value, int depth, java.util.IdentityHashMap<Object, Boolean> seen) {
        if (value == null || depth > maxDepth + 1 || seen.put(value, Boolean.TRUE) != null)
            return false;
        if (value instanceof Map<?, ?> map) {
            if (map.containsKey(TRUNCATED_MARKER_KEY))
                return true;
            for (Object v : map.values()) {
                if (findTruncatedMarker(v, depth + 1, seen))
                    return true;
            }
        } else if (value instanceof Collection<?> coll) {
            for (Object v : coll) {
                if (findTruncatedMarker(v, depth + 1, seen))
                    return true;
            }
        }
        return false;
    }
}
