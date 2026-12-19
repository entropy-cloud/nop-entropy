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
 * xlib 引用边提取器（WI7，plan 2616；设计 §4.2「xlib 边属 loader-ref/include」）：
 * `xpl:lib="...xlib"` 属性引用与 `c:include src="..."` 引用 → INCLUDE 边。
 *
 * 双路提取：XML 资源走 XNode 属性扫描；page.yaml/xlib 模板走文本扫描
 * （c:include 真实目标全部是 .xpl，不限定扩展名）。相对路径基于所在目录；
 * 目标存在性（collectedPaths + VFS）→ resolved，否则 resolved=false（诚实信封）。
 */
public class XlibRefEdgeExtractor implements IResourceEdgeExtractor {

    public static final String EXTRACTOR_ID = "xlib-ref-v1";
    private static final Pattern XPL_LIB_PATTERN = Pattern.compile("xpl:lib=\"([^\"]+\\.xlib)\"");
    private static final Pattern C_INCLUDE_PATTERN = Pattern.compile("<c:include\\s+src=\"([^\"]+)\"");

    @Override
    public Set<String> getSupportedFileTypes() {
        Set<String> types = new HashSet<>();
        types.add("view.xml");
        types.add("page.yaml");
        types.add("flux.yaml");
        types.add(".xlib");
        return types;
    }

    @Override
    public List<ResourceEdgeFact> extract(IResource resource, Object model, Set<String> collectedPaths) {
        List<ResourceEdgeFact> out = new ArrayList<>();
        String path = resource.getPath();
        String baseDir = path.substring(0, path.lastIndexOf('/') + 1);
        Set<String> seen = new HashSet<>();

        // view.xml：model 可能是注册组件模型的类型化对象（非 XNode）——一律 raw XNode 解析
        if (path.endsWith(".view.xml")) {
            XNode node = model instanceof XNode ? (XNode) model
                    : DslNodeLoader.INSTANCE.loadDslNodeFromResource(resource,
                            "/nop/schema/xui/xview.xdef",
                            io.nop.core.resource.IResourceDslNodeLoader.ResolvePhase.raw);
            if (node != null)
                scanXNode(node, baseDir, collectedPaths, seen, out);
        } else {
            // page.yaml/flux.yaml/xlib 模板：文本扫描（c:include src 与 xpl:lib）
            String text = readTextSafe(resource);
            if (text != null) {
                Matcher m = C_INCLUDE_PATTERN.matcher(text);
                while (m.find())
                    addEdgeFact(baseDir, m.group(1), collectedPaths, seen, out);
                Matcher lm = XPL_LIB_PATTERN.matcher(text);
                while (lm.find())
                    addEdgeFact(baseDir, lm.group(1), collectedPaths, seen, out);
            }
        }

        // page.yaml/flux.yaml：文本扫描 xpl:lib
        if (path.endsWith(".page.yaml") || path.endsWith(".flux.yaml")) {
            String text = readTextSafe(resource);
            if (text != null) {
                Matcher lm = XPL_LIB_PATTERN.matcher(text);
                while (lm.find())
                    addEdgeFact(baseDir, lm.group(1), collectedPaths, seen, out);
            }
        }
        return out;
    }

    private void scanXNode(XNode node, String baseDir, Set<String> collectedPaths,
                           Set<String> seen, List<ResourceEdgeFact> out) {
        node.forEachAttr((name, value) -> {
            if (name != null && name.endsWith("xpl:lib") && value != null) {
                String v = value.asString();
                if (v != null && v.endsWith(".xlib"))
                    addEdgeFact(baseDir, v, collectedPaths, seen, out);
            }
        });
        if (node.getChildren() != null) {
            for (XNode child : node.getChildren()) {
                scanXNode(child, baseDir, collectedPaths, seen, out);
            }
        }
    }

    private void addEdgeFact(String baseDir, String ref, Set<String> collectedPaths,
                             Set<String> seen, List<ResourceEdgeFact> out) {
        String target = ref.startsWith("/") ? ref : baseDir + ref;
        String key = target;
        if (!seen.add(key))
            return;
        boolean resolved = collectedPaths.contains(target)
                && VirtualFileSystem.instance().getResource(target).exists();
        ResourceEdgeFact fact = new ResourceEdgeFact();
        fact.setToPath(target);
        fact.setEdgeType("INCLUDE");
        fact.setSlotName("xlib-ref");
        fact.setResolved(resolved);
        fact.setHeuristic(false);
        fact.setExtractorId(EXTRACTOR_ID);
        out.add(fact);
    }

    private String readTextSafe(IResource resource) {
        try {
            return resource.readText();
        } catch (Exception e) {
            return null;
        }
    }
}
