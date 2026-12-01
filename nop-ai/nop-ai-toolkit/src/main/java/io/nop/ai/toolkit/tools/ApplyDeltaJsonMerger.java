package io.nop.ai.toolkit.tools;

import io.nop.core.lang.json.DeltaJsonOptions;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.lang.json.delta.JsonMerger;
import io.nop.core.lang.xml.XNode;
import io.nop.xlang.delta.DeltaMerger;
import io.nop.xlang.xdef.IXDefinition;
import io.nop.xlang.xdsl.DslModelHelper;
import io.nop.xlang.xdsl.XDslKeys;
import io.nop.xlang.xmeta.SchemaLoader;

import java.util.Map;

/**
 * apply-delta 的 JSON/YAML 差量合并，遵循平台既有分岔：
 *
 * <ul>
 *   <li>文档显式配置了 {@code x:schema}：由 xdef 把 JSON/YAML 模型转为 XNode，按 xdef
 *       根节点与文档命名空间执行 {@code DeltaMerger}，再用基于 XDef 的保真序列化
 *       （{@code DslModelHelper.dslNodeToJsonLossless}）+ {@code JsonTool} 写回；
 *       JSON/YAML 只是 XNode 的序列化形式，{@code x:*} 命名空间和扩展属性完整保留；</li>
 *   <li>普通 JSON/YAML（无 xdef）：走无 schema 的 {@code JsonMerger} 原生 Map 链路。</li>
 * </ul>
 */
class ApplyDeltaJsonMerger {

    static String schemaPath(Object base) {
        if (!(base instanceof Map<?, ?> map))
            return null;
        Object value = map.get(XDslKeys.DEFAULT.SCHEMA);
        return value instanceof String str && !str.isBlank() ? str : null;
    }

    /**
     * 带 x:schema 的标准路径：XDef 解析 → DeltaMerger（x 命名空间参与合并）
     * → 基于 XDef 的保真序列化（DslModelHelper.dslNodeToJsonLossless）。
     * JSON/YAML 在这里就是 XNode 的序列化形式，x:override/x:schema 等命名空间属性完整保留。
     */
    static String mergeSchemaNodesAndSerialize(XNode baseNode, XNode deltaNode,
                                               String schemaPath, String format) {
        IXDefinition xdef = SchemaLoader.loadXDefinition(schemaPath);

        new DeltaMerger(XDslKeys.of(baseNode)).merge(baseNode, deltaNode, xdef.getRootNode(), false);

        Object bean = DslModelHelper.dslNodeToJsonLossless(xdef.getRootNode(), baseNode);
        return "yaml".equals(format) ? JsonTool.serializeToYaml(bean) : JsonTool.serialize(bean, true);
    }

    /** 普通 JSON/YAML 的原生 Map 差量合并，不经过 XNode 字符串化。 */
    static String mergeWithoutSchemaAndSerialize(Object base, Object delta, String format) {
        Object merged = JsonMerger.instance().merge(base, delta);
        if (merged instanceof Map<?, ?> map && map.containsKey("x:extends")) {
            DeltaJsonOptions options = new DeltaJsonOptions();
            // 保留 x:override/x:extends，使合并结果可被再次 apply-delta
            options.setCleanDelta(false);
            merged = JsonTool.instance().buildDeltaBean((Map<String, Object>) map, Map.class, options);
        }
        // 与既有 XNode 链路保持一致：合并结果带 merge 标记，可再次参与差量合并
        if (merged instanceof Map<?, ?> map && !map.containsKey(XDslKeys.DEFAULT.OVERRIDE)) {
            ((Map<String, Object>) map).put(XDslKeys.DEFAULT.OVERRIDE, "merge");
        }
        return ApplyDeltaFormatCodec.serializePlain(merged, format);
    }
}
