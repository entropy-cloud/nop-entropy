package io.nop.ooxml.xlsx.chart;

import io.nop.core.lang.xml.XNode;

import java.util.Map;

/**
 * 部分第三方生成器（如 openpyxl）以【默认命名空间】（无前缀）序列化 drawing/chart XML，
 * 而解析器按标准前缀（xdr:/c:/a:）匹配标签。本工具把默认命名空间下的无前缀标签
 * 重写为标准前缀形式，使两种序列化等价解析。
 *
 * 仅当根元素声明了已知 OOXML 默认命名空间时才重命名；标准前缀形式的文件不受影响。
 */
public final class OfficeChartNsNormalizer {
    private static final Map<String, String> CANONICAL_PREFIX = Map.of(
            "http://schemas.openxmlformats.org/drawingml/2006/spreadsheetDrawing", "xdr",
            "http://schemas.openxmlformats.org/drawingml/2006/chart", "c",
            "http://schemas.openxmlformats.org/drawingml/2006/main", "a"
    );

    private OfficeChartNsNormalizer() {
    }

    public static XNode normalize(XNode node) {
        if (node == null)
            return null;

        String defaultNs = node.attrText("xmlns");
        if (defaultNs == null)
            return node;

        String prefix = CANONICAL_PREFIX.get(defaultNs);
        if (prefix == null)
            return node;

        String rootTag = node.getTagName();
        if (rootTag.indexOf(':') < 0) {
            node.setTagName(prefix + ":" + rootTag);
        }
        renameChildren(node, prefix, defaultNs);
        return node;
    }

    private static void renameChildren(XNode node, String prefix, String rootNs) {
        for (XNode child : node.getChildren()) {
            String tag = child.getTagName();
            // 子树内重新声明了不同的默认命名空间时保守跳过（OOXML drawing/chart 中不存在此形态）
            String childNs = child.attrText("xmlns");
            if (tag.indexOf(':') < 0 && (childNs == null || childNs.equals(rootNs))) {
                child.setTagName(prefix + ":" + tag);
            }
            renameChildren(child, prefix, rootNs);
        }
    }
}
