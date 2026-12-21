/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.protocol;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.json.JsonTool;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * M0 协议 schema 快照加载与 $ref 解析（plan 2594 Phase 1）。canonical 上游 =
 * nop-chaos-flux 仓库 packages/nop-debugger/protocol/（M0 冻结）；本仓快照唯一存放于
 * {@code src/main/resources/protocol/}（main/test 共用同一份，P2 triage F-09 删除
 * test 侧重复副本消除漂移），协议变更必须回上游 M0 schema 两端同步（flux roadmap M0 红线）。
 */
public final class ProtocolSchemas {
    private static final String RESOURCE_ROOT = "/protocol/";
    private static final Map<String, Map<String, Object>> CACHE = new ConcurrentHashMap<>();

    private ProtocolSchemas() {
    }

    public static Map<String, Object> load(String file) {
        return CACHE.computeIfAbsent(file, ProtocolSchemas::loadUncached);
    }

    private static Map<String, Object> loadUncached(String file) {
        java.io.InputStream in = ProtocolSchemas.class.getResourceAsStream(RESOURCE_ROOT + file);
        if (in == null)
            // 资源缺失是可预期失败：显式模块错误码 + 文件名定位（原实现 NPE 且不带文件名，F-09）
            throw new NopException(io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_PROTOCOL_INVALID)
                    .param("file", file)
                    .param("detail", "protocol schema snapshot missing: " + file);
        try {
            String text = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            // JsonTool 严格解析（重复键拒绝）——上游 methods.schema 根级等值重复 "type"
            // 键已于 2026-11-26 在 M0 上游修正（plan 2594 执行期随批），快照随批同步。
            return JsonTool.parseMap(text);
        } catch (java.io.IOException e) {
            throw new NopException(io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_PROTOCOL_INVALID)
                    .param("file", file).param("detail", "protocol schema snapshot unreadable: " + file).cause(e);
        }
    }

    public static ProtocolSchemaValidator validator() {
        return new ProtocolSchemaValidator(ProtocolSchemas::resolve);
    }

    /** 解析 {@code <file>.schema.json#/definitions/<name>} 形态的 $ref。 */
    @SuppressWarnings("unchecked")
    static Map<String, Object> resolve(String ref) {
        int hash = ref.indexOf('#');
        String file = hash < 0 ? ref : ref.substring(0, hash);
        // fixtures 引用带 $id 前缀（https://.../devtools/<file>#/...）——取末段文件名映射到快照
        int slash = file.lastIndexOf('/');
        if (slash >= 0)
            file = file.substring(slash + 1);
        String pointer = hash < 0 ? "" : ref.substring(hash + 1);
        Map<String, Object> document = load(file);
        if (pointer.isEmpty() || "/".equals(pointer))
            return document;
        Object current = document;
        for (String segment : pointer.split("/")) {
            if (segment.isEmpty())
                continue;
            if (!(current instanceof Map<?, ?> map) || !map.containsKey(segment))
                return null;
            current = map.get(segment);
        }
        return (Map<String, Object>) current;
    }
}
