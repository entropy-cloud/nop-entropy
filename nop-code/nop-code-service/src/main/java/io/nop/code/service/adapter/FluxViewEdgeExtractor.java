package io.nop.code.service.adapter;

import io.nop.code.core.resdep.IResourceEdgeExtractor;
import io.nop.code.core.resdep.ResourceEdgeFact;
import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.xlang.xdsl.DslNodeLoader;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * view/page 语义边提取器（WI6，plan 2615）：
 *
 * <ul>
 *   <li><b>biz-ref</b>：全树属性扫描 `@query|@mutation|@subscription:BizObj__method`
 *       与斜杠形式 `@mutation:save/id`（以根 bizObjName 补全）→ 目标 xbiz 资源；
 *       解析规则（plan F3）：父目录约定 `/nop/{m}/model/{Biz}/{Biz}.xbiz` 优先 →
 *       后缀 `/{Biz}.xbiz` → 多候选排序第一 → 无候选 resolved=false 且 toPath=bizObjName。</li>
 *   <li><b>flow</b>：action 节点 `then` 数组父子链 → FLOW 边（toPath=父#then#子 action 名）。</li>
 *   <li><b>include</b>：page.yaml `x:gen-extends` 文本中 `view="X.view.xml"` → page→view 边。</li>
 * </ul>
 * 无法静态解析的引用以 resolved=false 显式落库（诚实信封）。
 */
public class FluxViewEdgeExtractor implements IResourceEdgeExtractor {

    public static final String EXTRACTOR_ID = "flux-view-v1";
    private static final Pattern BIZ_REF_PATTERN =
            Pattern.compile("@(query|mutation|subscription):([A-Za-z0-9_]+)__([A-Za-z0-9_]+)");
    // plan 2649 Phase 3 收窄：组内不允许连续下划线（`__` 是完整 method 形态 `Biz__method`
    // 的分隔符），否则完整形态属性值会经本分支产出 verb=Biz__method 伪边；真斜杠形式
    // `@mutation:save/id`（含单个下划线的方法名）不受影响。
    private static final Pattern SLASH_REF_PATTERN =
            Pattern.compile("@(query|mutation|subscription):([A-Za-z0-9]+(?:_[A-Za-z0-9]+)*)(?:\\?|/|$)");
    private static final Pattern VIEW_REF_PATTERN =
            Pattern.compile("view=\"([A-Za-z0-9_./-]+\\.view\\.xml)\"");

    @Override
    public Set<String> getSupportedFileTypes() {
        Set<String> types = new HashSet<>();
        types.add("view.xml");
        types.add("page.yaml");
        types.add("flux.yaml");
        return types;
    }

    @Override
    public List<ResourceEdgeFact> extract(IResource resource, Object model, Set<String> collectedPaths) {
        List<ResourceEdgeFact> out = new ArrayList<>();
        String path = resource.getPath();
        String name = resource.getName();
        String baseDir = path.substring(0, path.lastIndexOf('/') + 1);

        if (name.endsWith(".view.xml")) {
            XNode node = model instanceof XNode ? (XNode) model
                    : DslNodeLoader.INSTANCE.loadDslNodeFromResource(resource,
                            "/nop/schema/xui/xview.xdef",
                            io.nop.core.resource.IResourceDslNodeLoader.ResolvePhase.raw);
            if (node != null) {
                String rootBizObj = node.attrText("bizObjName");
                collectBizRefs(node, rootBizObj, collectedPaths, out);
                collectFlowEdges(node, out);
            }
        } else if (name.endsWith(".page.yaml") || name.endsWith(".flux.yaml")) {
            // page：x:gen-extends 中 view 引用 → include 边（schema-less 读文本，plan F2 裁定）
            String text = readTextSafe(resource);
            if (text != null) {
                Matcher m = VIEW_REF_PATTERN.matcher(text);
                while (m.find()) {
                    String viewRef = m.group(1);
                    String viewPath = resolveRelative(baseDir, viewRef);
                    boolean resolved = collectedPaths.contains(viewPath)
                            && VirtualFileSystem.instance().getResource(viewPath).exists();
                    out.add(fact(viewPath, "INCLUDE", "gen-extends", resolved));
                }
            }
        }
        return out;
    }

    private void collectBizRefs(XNode node, String rootBizObj, Set<String> collectedPaths,
                                List<ResourceEdgeFact> out) {
        if (node == null)
            return;
        // 属性值扫描
        node.forEachAttr((name, value) -> {
            String v = value != null ? value.asString() : null;
            if (v != null)
                scanBizRef(v, rootBizObj, collectedPaths, out);
        });
        // 子节点递归
        if (node.getChildren() != null) {
            for (XNode child : node.getChildren()) {
                collectBizRefs(child, rootBizObj, collectedPaths, out);
            }
        }
    }

    private void scanBizRef(String text, String rootBizObj, Set<String> collectedPaths,
                            List<ResourceEdgeFact> out) {
        Matcher m = BIZ_REF_PATTERN.matcher(text);
        while (m.find()) {
            String bizObj = m.group(2);
            String method = m.group(3);
            out.add(resolveBizRefEdge(bizObj, method, collectedPaths));
        }
        Matcher sm = SLASH_REF_PATTERN.matcher(text);
        while (sm.find()) {
            String verb = sm.group(2);
            if (rootBizObj != null && !rootBizObj.isEmpty()) {
                out.add(resolveBizRefEdge(rootBizObj, verb, collectedPaths));
            } else {
                ResourceEdgeFact fact = fact(null, "BIZ_REF", verb, false);
                fact.setToPath("unresolved-slash-ref:" + verb);
                fact.setExtractorId(EXTRACTOR_ID + "-unresolved");
                out.add(fact);
            }
        }
    }

    private ResourceEdgeFact resolveBizRefEdge(String bizObj, String method, Set<String> collectedPaths) {
        String xbizPath = resolveXbiz(bizObj, collectedPaths);
        if (xbizPath != null) {
            return fact(xbizPath + "#" + method, "BIZ_REF", bizObj + "__" + method, true);
        }
        ResourceEdgeFact fact = fact(null, "BIZ_REF", bizObj + "__" + method, false);
        fact.setToPath(bizObj);
        fact.setExtractorId(EXTRACTOR_ID + "-unresolved");
        return fact;
    }

    /**
     * plan F3 规则：父目录约定优先 → 后缀匹配（多候选排序第一）→ null
     */
    static String resolveXbiz(String bizObj, Set<String> collectedPaths) {
        String convention = "/nop/model/" + bizObj + "/" + bizObj + ".xbiz";
        for (String p : collectedPaths) {
            if (p.endsWith(convention) || p.endsWith("/nop/" + bizObj + "/" + bizObj + ".xbiz")
                    || p.endsWith("/nop/code/model/" + bizObj + "/" + bizObj + ".xbiz"))
                return p;
        }
        String suffix = "/" + bizObj + ".xbiz";
        List<String> candidates = new ArrayList<>();
        for (String p : collectedPaths) {
            if (p.endsWith(suffix) && !p.contains("/_delta/"))
                candidates.add(p);
        }
        if (candidates.isEmpty())
            return null;
        candidates.sort(String::compareTo);
        return candidates.get(0);
    }

    private void collectFlowEdges(XNode node, List<ResourceEdgeFact> out) {
        // 节点名优先 id（业务可读），回退 action 类型名
        String nodeName = node.attrText("id");
        if (nodeName == null)
            nodeName = node.attrText("action");
        String action = node.attrText("action");
        if (nodeName != null && action != null && node.getChildren() != null) {
            for (XNode child : node.getChildren()) {
                if ("then".equals(child.getTagName()) && child.getChildren() != null) {
                    for (XNode step : child.getChildren()) {
                        String stepAction = step.attrText("action");
                        String stepName = step.attrText("id");
                        if (stepName == null)
                            stepName = stepAction;
                        if (stepAction != null) {
                            out.add(fact(nodeName + "#then#" + stepName, "FLOW",
                                    nodeName + ">" + stepAction, true));
                        }
                        collectFlowEdges(step, out);
                    }
                }
            }
        }
        if (node.getChildren() != null) {
            for (XNode child : node.getChildren()) {
                // F-nop-code-service-15：`then` 分支已在上方递归过其步骤，此处再递归会使
                // 深层步骤被访问 2^深度 次（重复 FLOW 事实）——跳过，保证单一递归路径
                if ("then".equals(child.getTagName()))
                    continue;
                collectFlowEdges(child, out);
            }
        }
    }

    private String resolveRelative(String baseDir, String ref) {
        if (ref.startsWith("/"))
            return ref;
        return baseDir + ref;
    }

    private String readTextSafe(IResource resource) {
        try {
            return resource.readText();
        } catch (Exception e) {
            return null;
        }
    }

    private ResourceEdgeFact fact(String toPath, String edgeType, String slotName, boolean resolved) {
        ResourceEdgeFact fact = new ResourceEdgeFact();
        fact.setToPath(toPath);
        fact.setEdgeType(edgeType);
        fact.setSlotName(slotName);
        fact.setResolved(resolved);
        fact.setHeuristic(false);
        fact.setExtractorId(EXTRACTOR_ID);
        return fact;
    }
}
