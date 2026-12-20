package io.nop.code.service.graph;

import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.code.core.util.DigestHelper;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.graph.api.Edge;
import io.nop.graph.impl.InMemoryGraph;
import io.nop.orm.IOrmTemplate;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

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

    /**
     * 指纹行序（WI10/plan 2619，WI16/plan 2641 收敛为唯一实现）：四键内容排序，
     * 不依赖 DB 返回顺序。
     */
    private static final Comparator<NopResourceDependency> FINGERPRINT_ORDER =
            Comparator.comparing(NopResourceDependency::getFromPath)
                    .thenComparing(NopResourceDependency::getToPath)
                    .thenComparing(NopResourceDependency::getEdgeType)
                    .thenComparing(NopResourceDependency::getDeltaLayer);

    private final IDaoProvider daoProvider;

    public ResourceGraphBuilder(IDaoProvider daoProvider) {
        this.daoProvider = daoProvider;
    }

    public InMemoryGraph build(String indexId) {
        return buildWithFingerprint(indexId).graph;
    }

    /**
     * 构建图并产出指纹（WI10/plan 2619）：指纹 = resolved 行按
     * (fromPath,toPath,edgeType,deltaLayer) 四键排序后 sha256（内容决定论，
     * 不依赖 DB 返回顺序）；extractors = extractorId:version 去重排序聚合。
     * 注意：指纹基于 resolved 行（与图的 resolved=false 过滤语义一致），但
     * 不含隐式 fragment 边——两者有意不同（plan 审查裁定）。
     */
    public GraphWithFingerprint buildWithFingerprint(String indexId) {
        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        List<NopResourceDependency> rows = dao.findAllByQuery(query);

        Fingerprint fingerprint = computeFingerprint(rows);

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
        return new GraphWithFingerprint(graph, fingerprint.fingerprint, fingerprint.extractors);
    }

    /**
     * 图指纹唯一实现（WI16/plan 2641）：供资源依赖索引服务与外部 store 导入器共用。
     * 只统计 resolved 行；空图 fingerprint=null、extractors=""。
     */
    public static Fingerprint computeFingerprint(Collection<NopResourceDependency> rows) {
        List<NopResourceDependency> resolvedRows = new ArrayList<>();
        Set<String> extractors = new TreeSet<>();
        for (NopResourceDependency row : rows) {
            if (!Boolean.TRUE.equals(row.getResolved()))
                continue;
            resolvedRows.add(row);
            extractors.add(row.getExtractorId() + ":" + row.getVersion());
        }
        resolvedRows.sort(FINGERPRINT_ORDER);

        StringBuilder fp = new StringBuilder();
        for (NopResourceDependency row : resolvedRows) {
            fp.append(row.getFromPath()).append('\n')
                    .append(row.getToPath()).append('\n')
                    .append(row.getEdgeType()).append('\n')
                    .append(row.getDeltaLayer()).append('\n');
        }
        String fingerprint = resolvedRows.isEmpty() ? null
                : DigestHelper.sha256Hex(fp.toString().getBytes(StandardCharsets.UTF_8)).substring(0, 64);
        return new Fingerprint(fingerprint, String.join(",", extractors));
    }

    /**
     * 图指纹回写唯一入口（WI16/plan 2641）：按 index 全量行重算并写
     * NopCodeIndex.graphFingerprint/graphExtractors。调用方负责事务/会话边界。
     */
    public static Fingerprint refreshIndexFingerprint(IDaoProvider daoProvider, IOrmTemplate ormTemplate,
                                                     String indexId) {
        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        Fingerprint fingerprint = computeFingerprint(dao.findAllByQuery(query));

        ormTemplate.runInSession(session -> {
            IEntityDao<NopCodeIndex> indexDao = daoProvider.daoFor(NopCodeIndex.class);
            NopCodeIndex index = indexDao.getEntityById(indexId);
            if (index == null)
                return null;
            // MANAGED 状态实体直接改字段，靠 session flush 落库（saveEntity 对 MANAGED 实体抛错）
            index.setGraphFingerprint(fingerprint.fingerprint);
            index.setGraphExtractors(fingerprint.extractors);
            session.flush();
            return null;
        });
        return fingerprint;
    }

    public static final class Fingerprint {
        public final String fingerprint;
        public final String extractors;

        public Fingerprint(String fingerprint, String extractors) {
            this.fingerprint = fingerprint;
            this.extractors = extractors;
        }
    }

    public static final class GraphWithFingerprint {
        public final InMemoryGraph graph;
        public final String fingerprint;
        public final String extractors;

        public GraphWithFingerprint(InMemoryGraph graph, String fingerprint, String extractors) {
            this.graph = graph;
            this.fingerprint = fingerprint;
            this.extractors = extractors;
        }
    }

    static double weightFor(String edgeType) {
        if ("BIZ_REF".equals(edgeType) || "ORM_REF".equals(edgeType))
            return 1.0;
        return 2.0;
    }
}
