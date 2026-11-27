package io.nop.ai.toolkit.tools;

import io.nop.commons.util.StringHelper;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.json.CompactJsonToXNodeTransformer;
import io.nop.core.lang.xml.json.CompactXNodeToJsonTransformer;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.core.resource.ResourceConstants;

/**
 * apply-delta 的 xml/json/yaml 编解码。JSON/YAML 使用仓库既有的紧凑 DSL 编码：
 * type/body/普通键，x:override 等扩展属性作为普通键保留。
 */
class ApplyDeltaFormatCodec {
    static String resolveFormat(String explicit, String path) {
        if (!StringHelper.isBlank(explicit)) {
            if (!"xml".equals(explicit) && !"json".equals(explicit) && !"yaml".equals(explicit)) {
                throw new IllegalArgumentException("Unsupported format: " + explicit);
            }
            return explicit;
        }

        String ext = StringHelper.fileExt(path);
        if (ext == null)
            return "xml";
        ext = ext.toLowerCase(java.util.Locale.ROOT);
        if (ResourceConstants.YAML_FILE_EXTS.contains(ext))
            return "yaml";
        if (ResourceConstants.JSON_FILE_EXTS.contains(ext))
            return "json";
        if ("xml".equals(ext))
            return "xml";
        // 未知后缀或无后缀保持历史默认
        return "xml";
    }

    static XNode parse(String text, String format) {
        if ("xml".equals(format))
            return XNodeParser.instance().parseFromText(null, text);

        Object plain;
        if ("json".equals(format)) {
            plain = JsonTool.parseNonStrict(null, text);
        } else if ("yaml".equals(format)) {
            plain = JsonTool.parseYaml(null, text);
        } else {
            throw new IllegalArgumentException("Unsupported format: " + format);
        }
        return new CompactJsonToXNodeTransformer().transformToXNode(plain);
    }

    static String serialize(XNode node, String format) {
        if ("xml".equals(format))
            return node.xml();

        if (!"json".equals(format) && !"yaml".equals(format))
            throw new IllegalArgumentException("Unsupported format: " + format);

        Object plain = normalize(new CompactXNodeToJsonTransformer().transformToObject(node));
        if ("json".equals(format))
            return JsonTool.serialize(plain, true);
        return JsonTool.serializeToYaml(plain);
    }

    /** 直接解析为普通 Java 对象（JSON/YAML 原生差量链路使用，保留标量类型）。 */
    static Object parsePlain(String text, String format) {
        if ("json".equals(format))
            return JsonTool.parseNonStrict(null, text);
        if ("yaml".equals(format))
            return JsonTool.parseYaml(null, text);
        throw new IllegalArgumentException("Unsupported format: " + format);
    }

    /** 序列化普通 Java 对象（JObject 叶子归一化后输出，避免 @loc= 污染）。 */
    static String serializePlain(Object value, String format) {
        Object plain = normalize(value);
        if ("json".equals(format))
            return JsonTool.serialize(plain, true);
        if ("yaml".equals(format))
            return JsonTool.serializeToYaml(plain);
        throw new IllegalArgumentException("Unsupported format: " + format);
    }

    static Object normalize(Object obj) {
        // CompactXNodeToJsonTransformer 返回的 JObject 叶子是 ValueWithLocation。
        // 若直接交给 JsonTool.serializeToYaml，叶子会被写成 "值@loc=..." 而污染输出，
        // 因此先 stringify 再 parseNonStrict，显式归一为普通 Map/List。
        return JsonTool.parseNonStrict(null, JsonTool.stringify(obj));
    }
}
