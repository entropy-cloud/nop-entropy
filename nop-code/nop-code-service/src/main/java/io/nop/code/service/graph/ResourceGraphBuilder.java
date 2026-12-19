package io.nop.code.service.graph;

import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.graph.api.Edge;
import io.nop.graph.impl.InMemoryGraph;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 资源依赖图构建器（WI8/plan 2617 Phase 2，设计 §4.4）：
 * NopResourceDependency 行 → InMemoryGraph。
 *
 * <ul>
 *   <li>边权：biz-ref=1、orm-ref=1、call=1、其余=2（设计 §4.4）。</li>
 *   <li>Edge.attrs 载每跳 provenance（deltaLayer/extractorId/heuristic）。</li>
 *   <li>resolved=false 的边不入图（披露信封非真实拓扑；resolved 值保留在 attrs）。</li>
 *   <li>fragment 节点（toPath 含 #）为合法节点，构建器为其补隐式 fragment→file
 *       零权重 Identity 边（plan F1：衔接 BIZ_REF fragment 目标与文件级 fromPath）。</li>
 * </ul>
 * 管理级索引域构建：每次查询重读全量边，接受（plan F7 javadoc 注明）。
 */
public class ResourceGraphBuilder {

    public static final String IMPLICIT_FRAGMENT_EDGE_TYPE = "__fragment_file__";

    private final IDaoProvider daoProvider;

    public ResourceGraphBuilder(IDaoProvider daoProvider) {
        this.daoProvider = daoProvider;
    }

    public InMemoryGraph build(String indexId) {
        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        List<NopResourceDependency> rows = dao.findAllByQuery(query);

        InMemoryGraph graph = new InMemoryGraph();
        for (NopResourceDependency row : rows) {
            if (!Boolean.TRUE.equals(row.getResolved()))
                continue; // resolved=false 为披露信封，非真实拓扑（plan F3）

            Edge edge = new Edge(row.getFromPath(), row.getToPath(), weightFor(row.getEdgeType()),
                    row.getEdgeType());
            Map<String, Object> attrs = new HashMap<>();
            attrs.put("deltaLayer", row.getDeltaLayer());
            attrs.put("extractorId", row.getExtractorId());
            attrs.put("resolved", row.getResolved());
            attrs.put("heuristic", row.getHeuristic());
            edge.setAttrs(attrs);
            graph.addEdge(edge);

            // F1：fragment 节点 → 文件节点隐式 Identity 边（零权重），衔接粒度断裂
            String toPath = row.getToPath();
            int hash = toPath.indexOf('#');
            if (hash > 0) {
                String fileNode = toPath.substring(0, hash);
                Edge implicit = new Edge(toPath, fileNode, 0.0, IMPLICIT_FRAGMENT_EDGE_TYPE);
                Map<String, Object> implicitAttrs = new HashMap<>();
                implicitAttrs.put("implicit", Boolean.TRUE);
                implicit.setAttrs(implicitAttrs);
                graph.addEdge(implicit);
            }
        }
        return graph;
    }

    static double weightFor(String edgeType) {
        if ("BIZ_REF".equals(edgeType) || "ORM_REF".equals(edgeType))
            return 1.0;
        return 2.0;
    }
}
