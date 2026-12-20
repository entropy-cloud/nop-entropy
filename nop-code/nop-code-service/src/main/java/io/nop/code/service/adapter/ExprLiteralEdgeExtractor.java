package io.nop.code.service.adapter;

import io.nop.code.core.resdep.IResourceEdgeExtractor;
import io.nop.code.core.resdep.ResourceEdgeFact;
import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.xlang.xdsl.DslNodeLoader;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 表达式字面量启发式提取器（WI18/plan 2640，设计 §6 风险 1）：依赖集覆盖不到的
 * XLang 表达式内字符串引用（动态 biz 名等）→ {@code EXPR_REF} 边，heuristic=true
 * （近似边显式标记，诚实信封）。
 *
 * 保守规则（宁漏勿噪）：仅字面量精确匹配，不做表达式求值——
 * <ul>
 *   <li>{@code @:...} 与 {@code ${...}} 表达式内的引号字符串（如 {@code label="@:'demo.xbiz' ..."}）；
 *       裸 {@code ${arg0}} 插值（内层无引用字面量）不产候选</li>
 *   <li>{@code biz:name} 前缀形态字面量</li>
 *   <li>{@code Name__method} 双下划线形态（bizObj 取 {@code __} 前段）</li>
 * </ul>
 * 目标经 collectedPaths + VFS 存在性定位（family 先例 XlibRefEdgeExtractor）；不可定位
 * 不产边（不产噪声 unresolved——未解析事实由 loader-ref 信封承载）。
 */
public class ExprLiteralEdgeExtractor implements IResourceEdgeExtractor {

    public static final String EDGE_TYPE_EXPR_REF = "EXPR_REF";
    public static final String EXTRACTOR_ID = "expr-ref-v1";

    /** @: 表达式段（取到值末尾，引号由 QUOTED_STR 提取）或 ${...} 插值段 */
    private static final Pattern EXPR_SEGMENT = Pattern.compile("@:(.*)|\\$\\{([^}]*)\\}");
    private static final Pattern QUOTED_STR = Pattern.compile("['\"]([A-Za-z0-9._/\\-]+)['\"]");
    /** biz:name 前缀形态 */
    private static final Pattern BIZ_PREFIX = Pattern.compile("\\bbiz:([A-Za-z0-9._/\\-]+)");
    /** Name__method 双下划线形态（bizObj 取前段） */
    private static final Pattern DOUBLE_UNDER =
            Pattern.compile("\\b([A-Za-z][A-Za-z0-9._\\-]*)__[A-Za-z0-9]+\\b");

    @Override
    public Set<String> getSupportedFileTypes() {
        // 保守选择 UI 模型载体（审查裁定：与 FluxView/XlibRef 在 view.xml 上共存，
        // EXPR_REF 独立 edgeType 无唯一键冲突）
        Set<String> types = new HashSet<>();
        types.add("view.xml");
        types.add("page.yaml");
        return types;
    }

    @Override
    public List<ResourceEdgeFact> extract(IResource resource, Object model, Set<String> collectedPaths) {
        List<ResourceEdgeFact> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        String path = resource.getPath();
        if (path.endsWith(".view.xml")) {
            // model 可能是注册组件模型的类型化对象（非 XNode）——一律 raw XNode 解析（family 先例）
            XNode node = model instanceof XNode ? (XNode) model
                    : DslNodeLoader.INSTANCE.loadDslNodeFromResource(resource,
                            "/nop/schema/xui/xview.xdef",
                            io.nop.core.resource.IResourceDslNodeLoader.ResolvePhase.raw);
            if (node != null) {
                StringBuilder buf = new StringBuilder();
                collectText(node, buf);
                scanLiterals(buf.toString(), collectedPaths, seen, out);
            }
        } else {
            String text = readTextSafe(resource);
            if (text != null)
                scanLiterals(text, collectedPaths, seen, out);
        }
        return out;
    }

    private void scanLiterals(String text, Set<String> collectedPaths, Set<String> seen,
                              List<ResourceEdgeFact> out) {
        if (text == null || text.isEmpty())
            return;
        Set<String> candidates = new LinkedHashSet<>();
        Matcher expr = EXPR_SEGMENT.matcher(text);
        while (expr.find()) {
            String seg = expr.group(1) != null ? expr.group(1) : expr.group(2);
            if (seg == null)
                continue;
            Matcher q = QUOTED_STR.matcher(seg);
            while (q.find())
                candidates.add(q.group(1));
        }
        Matcher biz = BIZ_PREFIX.matcher(text);
        while (biz.find())
            candidates.add(biz.group(1));
        Matcher du = DOUBLE_UNDER.matcher(text);
        while (du.find())
            candidates.add(du.group(1));

        for (String name : candidates) {
            String target = resolve(name, collectedPaths);
            if (target == null)
                continue; // 宁漏勿噪：不可定位不产边
            String key = EDGE_TYPE_EXPR_REF + "|" + target;
            if (!seen.add(key))
                continue;
            ResourceEdgeFact fact = new ResourceEdgeFact();
            fact.setToPath(target);
            fact.setEdgeType(EDGE_TYPE_EXPR_REF);
            fact.setSlotName("expr-literal");
            fact.setExtractorId(EXTRACTOR_ID);
            fact.setResolved(true);
            fact.setHeuristic(true);
            out.add(fact);
        }
    }

    /** collectedPaths 成员 + VFS 存在性兜底（family 先例），后缀匹配 */
    private String resolve(String name, Set<String> collectedPaths) {
        if (name == null || name.isEmpty())
            return null;
        Set<String> paths = collectedPaths instanceof Set
                ? (Set<String>) collectedPaths : new HashSet<>(collectedPaths);
        String suffix = name.startsWith("/") ? name : "/" + name;
        for (String p : paths) {
            if ((p.equals(name) || p.endsWith(suffix))
                    && VirtualFileSystem.instance().getResource(p).exists())
                return p;
        }
        return null;
    }

    private void collectText(XNode node, StringBuilder buf) {
        node.forEachAttr((name, value) -> {
            if (value != null) {
                String v = value.asString();
                if (v != null)
                    buf.append(' ').append(v);
            }
        });
        if (node.getChildren() != null) {
            for (XNode child : node.getChildren())
                collectText(child, buf);
        }
    }

    private String readTextSafe(IResource resource) {
        try {
            return resource.readText();
        } catch (Exception e) {
            return null;
        }
    }
}
