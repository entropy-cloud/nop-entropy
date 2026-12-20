package io.nop.code.service.adapter;

import io.nop.biz.BizConstants;
import io.nop.biz.model.BizActionModel;
import io.nop.biz.model.BizLoaderModel;
import io.nop.biz.model.BizModel;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.xlang.xdsl.DslModelParser;
import io.nop.xlang.xmeta.IObjPropMeta;
import io.nop.xlang.xmeta.ISchema;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * orm-ref 血缘提取器（WI5，plan 2614）：从 xbiz action/loader 的 return/arg schema
 * 提取对实体字段（xmeta prop）的引用，落 ORM_REF 边（slot 级：toPath =
 * 目标xmeta路径#propName）。
 *
 * 诚实信封：bizObjName（含 THIS_OBJ）解析不到已索引 xmeta → schema 级边
 * resolved=false；纯 &lt;source&gt;/graphql:type 无静态字段事实 → 不产边。
 * 递归深度 1 层（prop 内层 schema 不再展开）。
 */
public class OrmRefEdgeExtractor {

    public static final String EDGE_TYPE_ORM_REF = "ORM_REF";
    public static final String EXTRACTOR_ID = "orm-ref-v1";
    public static final String EXTRACTOR_ID_UNRESOLVED = "orm-ref-unresolved";

    /** 一条 ORM_REF 边的轻量描述（由调用方经 addEdge 落库） */
    public static class OrmRefEdge {
        public final String toPath;
        public final boolean resolved;
        public final String extractorId;
        public final String slotName;

        public OrmRefEdge(String toPath, boolean resolved, String extractorId, String slotName) {
            this.toPath = toPath;
            this.resolved = resolved;
            this.extractorId = extractorId;
            this.slotName = slotName;
        }
    }

    public List<OrmRefEdge> extract(IResource resource, Collection<String> collectedPaths) {
        List<OrmRefEdge> out = new ArrayList<>();
        Set<String> paths = collectedPaths instanceof Set ? (Set<String>) collectedPaths
                : new HashSet<>(collectedPaths);
        Object parsed = new DslModelParser(BizConstants.XDEF_BIZ).parseFromResource(resource, true);
        if (!(parsed instanceof BizModel))
            return out;
        BizModel bizModel = (BizModel) parsed;

        if (bizModel.getActions() != null) {
            for (BizActionModel action : bizModel.getActions()) {
                collectFromReturn(action.getName(), action.getReturn(), paths, out);
                if (action.getArgs() != null) {
                    for (int i = 0; i < action.getArgs().size(); i++) {
                        io.nop.biz.model.BizActionArgModel arg = action.getArgs().get(i);
                        collectFromSchema(action.getName() + "/" + arg.getName(), arg.getSchema(), paths, out);
                    }
                }
            }
        }
        if (bizModel.getLoaders() != null) {
            for (BizLoaderModel loader : bizModel.getLoaders()) {
                collectFromReturn(loader.getName(), loader.getReturn(), paths, out);
            }
        }
        // 确定性去重（同 toPath+extractorId 只留一条；防御解析层重复产出）
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        List<OrmRefEdge> deduped = new ArrayList<>();
        for (OrmRefEdge e : out) {
            String key = e.toPath + "|" + e.extractorId;
            if (seen.add(key))
                deduped.add(e);
        }
        return deduped;
    }

    private void collectFromReturn(String owner, io.nop.biz.model.BizReturnModel ret,
                                   Set<String> paths, List<OrmRefEdge> out) {
        if (ret == null)
            return;
        collectFromSchema(owner, ret.getSchema(), paths, out);
    }

    /**
     * 深度 1 层：schema 自身 bizObjName 或各 prop 的 bizObjName/refBizObjName
     */
    private void collectFromSchema(String owner, ISchema schema, Set<String> paths, List<OrmRefEdge> out) {
        if (schema == null)
            return;

        String schemaObj = schema.getBizObjName();
        if (schemaObj != null) {
            String schemaTarget = resolveXmeta(schemaObj, paths);
            if (schemaTarget == null) {
                // THIS_OBJ 或未索引对象：schema 级 resolved=false 边（诚实信封）
                out.add(new OrmRefEdge(schemaObj, false, EXTRACTOR_ID_UNRESOLVED, owner));
                // 深度 1：prop 内层不再展开
                return;
            }
            if (schema.getProps() != null) {
                for (IObjPropMeta prop : schema.getProps()) {
                    // prop 自带 bizObjName（跨对象引用）优先，否则落到父 schema 的目标
                    String propObj = prop.getRefBizObjName();
                    String propTarget = propObj != null ? resolveXmeta(propObj, paths) : null;
                    if (propTarget != null) {
                        out.add(new OrmRefEdge(propTarget + "#" + prop.getName(), true, EXTRACTOR_ID, owner));
                    } else if (propObj != null) {
                        out.add(new OrmRefEdge(propObj, false, EXTRACTOR_ID_UNRESOLVED, owner));
                    } else {
                        out.add(new OrmRefEdge(schemaTarget + "#" + prop.getName(), true, EXTRACTOR_ID, owner));
                    }
                }
            }
            // 深度 1：prop 内层 schema 的 props 不再展开（plan F5 裁定）
            return;
        }

        if (schema.getProps() == null)
            return;
        for (IObjPropMeta prop : schema.getProps()) {
            String refObj = prop.getRefBizObjName();
            if (refObj == null)
                continue;
            String target = resolveXmeta(refObj, paths);
            if (target != null) {
                out.add(new OrmRefEdge(target + "#" + prop.getName(), true, EXTRACTOR_ID, owner));
            } else {
                out.add(new OrmRefEdge(refObj, false, EXTRACTOR_ID_UNRESOLVED, owner));
            }
        }
    }

    /**
     * 解析基准（plan 2614 F5）：路径集成员 **且** VFS 存在性兜底——增量重收集小集合
     * 模式下仍可靠。plan 2649 Phase 3：排除 _delta 副本（delta 不是解析基准，命中会导致
     * 指纹随 collectedPaths 内容漂移），多候选按字典序取第一（与迭代顺序无关的确定性）。
     */
    private String resolveXmeta(String bizObjName, Set<String> paths) {
        if (bizObjName == null || bizObjName.isEmpty())
            return null;
        String suffix = "/" + bizObjName + ".xmeta";
        List<String> candidates = new ArrayList<>();
        for (String p : paths) {
            if (p.contains("/_delta/"))
                continue;
            if (p.endsWith(suffix) && VirtualFileSystem.instance().getResource(p).exists())
                candidates.add(p);
        }
        if (candidates.isEmpty())
            return null;
        candidates.sort(String::compareTo);
        return candidates.get(0);
    }
}
