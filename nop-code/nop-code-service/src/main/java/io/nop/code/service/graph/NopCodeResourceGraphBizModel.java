package io.nop.code.service.graph;

import io.nop.api.core.annotations.directive.Auth;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.ioc.InjectValue;
import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.exceptions.NopException;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.code.service.NopCodeErrors;
import io.nop.graph.algorithm.ImpactPropagator;
import io.nop.graph.algorithm.PathQueryExecutor;
import io.nop.graph.api.Edge;
import io.nop.graph.api.ImpactConfig;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.api.core.beans.query.QueryBean;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static io.nop.code.service.NopCodeErrors.ARG_INDEX_ID;
import static io.nop.code.service.NopCodeErrors.ARG_LIMIT;
import static io.nop.code.service.NopCodeErrors.ERR_CODE_INVALID_LIMIT;
import static io.nop.code.service.NopCodeErrors.ERR_CODE_QUERY_LIMIT_EXCEEDED;

/**
 * 资源依赖图查询面（WI3，roadmap deep-analysis；设计 deep-nop-analysis-design.md §2 L3 / §5 包络约束）。
 *
 * 复用 BizModel 机制但不复用 exportGraph 的 50000 边截断通道：独立有界出口——
 * limit 缺省 100、硬上限可配置，超限 fail-fast 抛错而非静默截断。
 */
@BizModel("NopCodeResourceGraph")
public class NopCodeResourceGraphBizModel {

    static final int DEFAULT_LIMIT = 100;

    /** 有界出口硬上限（fail-fast 不截断），可用配置覆盖 */
    @InjectValue("@cfg:nop.code.resource-index.query-limit|1000")
    protected int maxLimit;

    /** findTracePath k 硬上限（WI8） */
    @InjectValue("@cfg:nop.code.resource-index.max-trace-k|10")
    protected int maxTraceK;

    /** findTracePath maxHops 硬上限（WI8） */
    @InjectValue("@cfg:nop.code.resource-index.max-trace-hops|12")
    protected int maxTraceHops;

    /**
     * getTraceImpact 传播节点上限（plan 2649 Phase 1 裁定：原硬编码 10_000 提为配置，
     * 命中上限时响应带 truncated 标志——不静默截断）
     */
    @InjectValue("@cfg:nop.code.resource-index.max-impact-nodes|10000")
    protected int maxImpactNodes;

    public void setMaxImpactNodes(int maxImpactNodes) {
        this.maxImpactNodes = maxImpactNodes;
    }

    @Inject
    protected IDaoProvider daoProvider;

    /** findTracePath k 缺省（WI8） */
    private static final int DEFAULT_TRACE_K = 3;
    /** findTracePath maxHops 缺省（WI8） */
    private static final int DEFAULT_TRACE_MAX_HOPS = 6;

    @BizQuery
    @Auth(roles = "admin")
    public List<ResourceDependencyEdgeDto> getResourceDeps(@io.nop.api.core.annotations.core.Name("indexId") String indexId,
                                                           @io.nop.api.core.annotations.core.Name("path") String path,
                                                           @io.nop.api.core.annotations.core.Name("limit") Integer limit) {
        QueryBean query = baseQuery(indexId, path, limit);
        query.addFilter(io.nop.api.core.beans.FilterBeans.eq("fromPath", path));
        query.addOrderField("toPath", false);
        return map(daoProvider.daoFor(NopResourceDependency.class).findAllByQuery(query));
    }

    @BizQuery
    @Auth(roles = "admin")
    public List<ResourceDependencyEdgeDto> getReverseResourceDeps(@io.nop.api.core.annotations.core.Name("indexId") String indexId,
                                                                  @io.nop.api.core.annotations.core.Name("path") String path,
                                                                  @io.nop.api.core.annotations.core.Name("limit") Integer limit) {
        QueryBean query = baseQuery(indexId, path, limit);
        query.addFilter(io.nop.api.core.beans.FilterBeans.eq("toPath", path));
        query.addOrderField("fromPath", false);
        return map(daoProvider.daoFor(NopResourceDependency.class).findAllByQuery(query));
    }

    @BizQuery
    @Auth(roles = "admin")
    public List<ResourceDependencyEdgeDto> getDeltaOverrides(@io.nop.api.core.annotations.core.Name("indexId") String indexId,
                                                             @io.nop.api.core.annotations.core.Name("path") String path,
                                                             @io.nop.api.core.annotations.core.Name("limit") Integer limit) {
        QueryBean query = baseQuery(indexId, path, limit);
        query.addFilter(io.nop.api.core.beans.FilterBeans.eq("edgeType", "DELTA_OVERRIDE"));
        query.addFilter(io.nop.api.core.beans.FilterBeans.or(
                io.nop.api.core.beans.FilterBeans.eq("fromPath", path),
                io.nop.api.core.beans.FilterBeans.eq("toPath", path)));
        query.addOrderField("layerPriority", false);
        // F-nop-code-service-14：补确定性次级排序键——同 layerPriority 行的取舍不再由 DB 决定
        query.addOrderField("fromPath", false);
        query.addOrderField("toPath", false);
        return map(daoProvider.daoFor(NopResourceDependency.class).findAllByQuery(query));
    }

    /**
     * WI8 全链路路径查询（plan 2617 Phase 2，设计 §4.4）：资源图 k 最短路，
     * 节点序列 + 每跳 provenance。管理级索引域构建——每次查询重读全量边（plan F7）。
     */
    @BizQuery
    @Auth(roles = "admin")
    public List<TracePathDto> findTracePath(@io.nop.api.core.annotations.core.Name("indexId") String indexId,
                                            @io.nop.api.core.annotations.core.Name("fromPath") String fromPath,
                                            @io.nop.api.core.annotations.core.Name("toPath") String toPath,
                                            @io.nop.api.core.annotations.core.Name("k") Integer k,
                                            @io.nop.api.core.annotations.core.Name("maxHops") Integer maxHops) {
        if (indexId == null || indexId.isEmpty())
            throw new NopException(NopCodeErrors.ERR_CODE_INDEX_NOT_FOUND).param(ARG_INDEX_ID, indexId);
        int effectiveK = k == null ? DEFAULT_TRACE_K : k;
        int effectiveMaxHops = maxHops == null ? DEFAULT_TRACE_MAX_HOPS : maxHops;
        if (effectiveK <= 0)
            throw new NopException(ERR_CODE_INVALID_LIMIT).param(ARG_LIMIT, effectiveK);
        if (effectiveMaxHops <= 0)
            throw new NopException(ERR_CODE_INVALID_LIMIT).param(ARG_LIMIT, effectiveMaxHops);
        // 包络 fail-fast（plan F5：新建辅助而非复用 baseQuery）
        if (effectiveK > maxTraceK)
            throw new NopException(ERR_CODE_QUERY_LIMIT_EXCEEDED)
                    .param(ARG_LIMIT, effectiveK).param("maxLimit", maxTraceK);
        if (effectiveMaxHops > maxTraceHops)
            throw new NopException(ERR_CODE_QUERY_LIMIT_EXCEEDED)
                    .param(ARG_LIMIT, effectiveMaxHops).param("maxLimit", maxTraceHops);

        io.nop.graph.impl.InMemoryGraph graph = new ResourceGraphBuilder(daoProvider).build(indexId);
        List<PathQueryExecutor.PathResult> paths =
                PathQueryExecutor.findKShortestPaths(graph, fromPath, toPath, effectiveK, effectiveMaxHops);
        List<TracePathDto> out = new ArrayList<>();
        for (PathQueryExecutor.PathResult path : paths) {
            TracePathDto dto = new TracePathDto();
            dto.setNodeIds(path.nodeIds());
            List<Map<String, Object>> hops = new ArrayList<>();
            for (Edge edge : path.edges()) {
                Map<String, Object> hop = new HashMap<>();
                hop.put("from", edge.getSourceId());
                hop.put("to", edge.getTargetId());
                hop.put("edgeType", edge.getType());
                hop.put("weight", edge.getWeight());
                if (edge.getAttrs() != null) {
                    hop.put("deltaLayer", edge.getAttrs().get("deltaLayer"));
                    hop.put("extractorId", edge.getAttrs().get("extractorId"));
                    hop.put("resolved", edge.getAttrs().get("resolved"));
                    hop.put("implicit", edge.getAttrs().get("implicit"));
                }
                hops.add(hop);
            }
            dto.setHops(hops);
            dto.setTotalWeight(path.totalWeight());
            out.add(dto);
        }
        return out;
    }

    /**
     * WI9 跨层影响分析（plan 2618，设计 §4.4）：资源图双向传播后按方向选择结果列表。
     * 边方向为 consumer→dependency（page→view→xbiz→meta），故 down（字段→页面）
     * 对应 propagate 的 upstream 列表；riskLevel 为双向计算（DTO 附注）。
     */
    @BizQuery
    @Auth(roles = "admin")
    public Map<String, Object> getTraceImpact(@io.nop.api.core.annotations.core.Name("indexId") String indexId,
                                              @io.nop.api.core.annotations.core.Name("path") String path,
                                              @io.nop.api.core.annotations.core.Name("direction") String direction,
                                              @io.nop.api.core.annotations.core.Name("maxHops") Integer maxHops) {
        if (indexId == null || indexId.isEmpty())
            throw new NopException(NopCodeErrors.ERR_CODE_INDEX_NOT_FOUND).param(ARG_INDEX_ID, indexId);
        if (!"up".equals(direction) && !"down".equals(direction))
            throw new NopException(NopCodeErrors.ERR_CODE_INVALID_PATH)
                    .param(NopCodeErrors.ARG_PATH, "direction=" + direction);
        int depth = maxHops == null ? DEFAULT_TRACE_MAX_HOPS : maxHops;
        if (depth <= 0)
            throw new NopException(ERR_CODE_INVALID_LIMIT).param(ARG_LIMIT, depth);
        if (depth > maxTraceHops)
            throw new NopException(ERR_CODE_QUERY_LIMIT_EXCEEDED)
                    .param(ARG_LIMIT, depth).param("maxLimit", maxTraceHops);

        io.nop.graph.impl.InMemoryGraph graph = new ResourceGraphBuilder(daoProvider).build(indexId);
        ImpactConfig config = new ImpactConfig();
        config.setMaxDepth(depth);
        config.setMaxNodes(maxImpactNodes);
        io.nop.graph.api.ImpactResult result = ImpactPropagator.propagate(graph, path, config);

        List<? extends Object> impacted = "down".equals(direction)
                ? result.getUpstream()
                : result.getDownstream();
        boolean truncated = impacted.size() >= maxImpactNodes;
        List<Map<String, Object>> impactedNodes = new ArrayList<>();
        for (Object n : impacted) {
            Map<String, Object> node = new HashMap<>();
            if (n instanceof io.nop.graph.api.ImpactedNode in) {
                node.put("nodeId", in.getNodeId());
                node.put("depth", in.getDepth());
            } else {
                node.put("nodeId", String.valueOf(n));
            }
            impactedNodes.add(node);
        }
        Map<String, Object> out = new HashMap<>();
        out.put("direction", direction);
        out.put("impactedNodes", impactedNodes);
        out.put("riskLevel", result.getRiskLevel());
        out.put("truncated", truncated);
        out.put("note", "riskLevel computed over both directions");
        return out;
    }

    /**
     * WI10 图指纹（plan 2619，设计 §4.4）：全图边排序哈希 + 提取器集合，
     * 外部消费方检测索引漂移。index 不存在 fail-fast。
     */
    @BizQuery
    @Auth(roles = "admin")
    public Map<String, Object> getGraphFingerprint(@io.nop.api.core.annotations.core.Name("indexId") String indexId) {
        if (indexId == null || indexId.isEmpty())
            throw new NopException(NopCodeErrors.ERR_CODE_INDEX_NOT_FOUND).param(ARG_INDEX_ID, indexId);
        io.nop.code.dao.entity.NopCodeIndex index =
                daoProvider.daoFor(io.nop.code.dao.entity.NopCodeIndex.class).getEntityById(indexId);
        if (index == null)
            throw new NopException(NopCodeErrors.ERR_CODE_INDEX_NOT_FOUND).param(ARG_INDEX_ID, indexId);
        Map<String, Object> out = new HashMap<>();
        out.put("fingerprint", index.getGraphFingerprint());
        out.put("extractors", index.getGraphExtractors());
        return out;
    }

    /**
     * WI11 知识缺口看板数据面（plan 2620，设计 §4.5）：资源依赖图的诚实信封查询。
     * 返回三类结构化缺口：unresolved 边 / heuristic 近似边 / 固定 provenComplete=false。
     * 外部消费方（UI/导出）不得省略 gaps 字段。
     */
    @BizQuery
    @Auth(roles = "admin")
    public Map<String, Object> getGraphGaps(@io.nop.api.core.annotations.core.Name("indexId") String indexId) {
        if (indexId == null || indexId.isEmpty())
            throw new NopException(NopCodeErrors.ERR_CODE_INDEX_NOT_FOUND).param(ARG_INDEX_ID, indexId);
        io.nop.code.dao.entity.NopCodeIndex index =
                daoProvider.daoFor(io.nop.code.dao.entity.NopCodeIndex.class).getEntityById(indexId);
        if (index == null)
            throw new NopException(NopCodeErrors.ERR_CODE_INDEX_NOT_FOUND).param(ARG_INDEX_ID, indexId);

        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        query.addFilter(FilterBeans.eq("resolved", false));
        // plan 2649 Phase 1 裁定（F-nop-code-service-03 前半）：gaps 面与其他有界出口同包络——
        // 计数可全量（summary 只报数字），列表超 maxLimit 即 fail-fast，不无界返回
        long unresolvedCount = dao.countByQuery(query);
        if (unresolvedCount > maxLimit)
            throw new NopException(ERR_CODE_QUERY_LIMIT_EXCEEDED)
                    .param(ARG_LIMIT, unresolvedCount).param("maxLimit", maxLimit);
        List<NopResourceDependency> unresolved = dao.findAllByQuery(query);

        QueryBean hQuery = new QueryBean();
        hQuery.addFilter(FilterBeans.eq("indexId", indexId));
        hQuery.addFilter(FilterBeans.eq("heuristic", true));
        long heuristicCount = dao.countByQuery(hQuery);
        if (heuristicCount > maxLimit)
            throw new NopException(ERR_CODE_QUERY_LIMIT_EXCEEDED)
                    .param(ARG_LIMIT, heuristicCount).param("maxLimit", maxLimit);
        List<NopResourceDependency> heuristic = dao.findAllByQuery(hQuery);

        List<Map<String, Object>> unresolvedList = new ArrayList<>();
        for (NopResourceDependency e : unresolved) {
            Map<String, Object> item = new HashMap<>();
            item.put("fromPath", e.getFromPath());
            item.put("toPath", e.getToPath());
            item.put("edgeType", e.getEdgeType());
            item.put("extractorId", e.getExtractorId());
            item.put("deltaLayer", e.getDeltaLayer());
            unresolvedList.add(item);
        }

        List<Map<String, Object>> heuristicList = new ArrayList<>();
        for (NopResourceDependency e : heuristic) {
            Map<String, Object> item = new HashMap<>();
            item.put("fromPath", e.getFromPath());
            item.put("toPath", e.getToPath());
            item.put("extractorId", e.getExtractorId());
            heuristicList.add(item);
        }

        Map<String, Object> summary = new HashMap<>();
        summary.put("unresolvedCount", unresolvedCount);
        summary.put("heuristicCount", heuristicCount);
        summary.put("provenComplete", false);

        Map<String, Object> out = new HashMap<>();
        out.put("unresolvedEdges", unresolvedList);
        out.put("heuristicEdges", heuristicList);
        out.put("summary", summary);
        return out;
    }

    /**
     * WI12 合成 `(root)` 分区（plan 2635，审查 M-a 裁定）：resolveModuleId 对根/单段路径
     * 返回 null 的行由此分区承载，避免不可达。
     */
    public static final String ROOT_PARTITION = "(root)";

    /**
     * WI12 分区枚举（plan 2635 Phase 1，审查 M-b）：distinct moduleId（null 计为 `(root)`），
     * 工作台分区选择器的数据源。index 不存在 fail-fast。
     */
    @BizQuery
    @Auth(roles = "admin")
    public List<String> getResourceGraphModules(@io.nop.api.core.annotations.core.Name("indexId") String indexId) {
        requireIndex(indexId);
        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        query.addField(io.nop.api.core.beans.query.QueryFieldBean.forField("moduleId"));
        query.setDistinct(true);
        List<NopResourceDependency> rows = dao.findAllByQuery(query);
        List<String> modules = new ArrayList<>();
        for (NopResourceDependency row : rows) {
            modules.add(row.getModuleId() == null ? ROOT_PARTITION : row.getModuleId());
        }
        java.util.Collections.sort(modules);
        return modules;
    }

    /**
     * WI12 按模块分区的有界资源图出口（plan 2635 Phase 1，设计 §5 包络约束）：
     * 单模块一页节点（出边 + 跨模块入边），nextCursor 按 fromPath 序推进。
     * moduleId 缺失 fail-fast（新增 ERR_CODE_MODULE_REQUIRED）——分区是本出口存在的理由，
     * 不提供无分区全量拉取；limit 包络与 getResourceDeps 一致，越界 fail-fast 不截断。
     */
    @BizQuery
    @Auth(roles = "admin")
    public ResourceGraphPageDto getResourceGraphPage(@io.nop.api.core.annotations.core.Name("indexId") String indexId,
                                                     @io.nop.api.core.annotations.core.Name("moduleId") String moduleId,
                                                     @io.nop.api.core.annotations.core.Name("cursor") String cursor,
                                                     @io.nop.api.core.annotations.core.Name("limit") Integer limit) {
        requireIndex(indexId);
        if (moduleId == null || moduleId.isEmpty())
            throw new NopException(NopCodeErrors.ERR_CODE_MODULE_REQUIRED).param(NopCodeErrors.ARG_INDEX_ID, indexId);
        int effective = requirePositiveLimit(limit);

        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        if (ROOT_PARTITION.equals(moduleId)) {
            query.addFilter(FilterBeans.isNull("moduleId"));
        } else {
            query.addFilter(FilterBeans.eq("moduleId", moduleId));
        }
        if (cursor != null && !cursor.isEmpty())
            query.addFilter(FilterBeans.gt("fromPath", cursor));
        // plan 2649 Phase 1 裁定（F-nop-code-service-02）：游标按节点推进——先取一页
        // distinct fromPath（limit+1 探测下一页），再取这些节点的全部出边。本页节点
        // 出边总数超 maxLimit 时 fail-fast，不静默丢弃边界节点的剩余出边
        query.addField(io.nop.api.core.beans.query.QueryFieldBean.forField("fromPath"));
        query.setDistinct(true);
        query.addOrderField("fromPath", false);
        query.setLimit(effective + 1);
        List<NopResourceDependency> nodeRows = dao.findAllByQuery(query);
        boolean hasMore = nodeRows.size() > effective;
        if (hasMore)
            nodeRows = nodeRows.subList(0, effective);

        List<String> nodePaths = new ArrayList<>(nodeRows.size());
        for (NopResourceDependency row : nodeRows)
            nodePaths.add(row.getFromPath());

        // 按 fromPath 聚合出边；重复 fromPath 的多条边归入同一节点（不占额外节点配额）
        java.util.LinkedHashMap<String, ResourceGraphNodeDto> nodes = new java.util.LinkedHashMap<>();
        if (!nodePaths.isEmpty()) {
            QueryBean edgeQuery = new QueryBean();
            edgeQuery.addFilter(FilterBeans.eq("indexId", indexId));
            edgeQuery.addFilter(FilterBeans.in("fromPath", nodePaths));
            edgeQuery.addOrderField("fromPath", false);
            edgeQuery.addOrderField("toPath", false);
            edgeQuery.setLimit(maxLimit + 1);
            List<NopResourceDependency> rows = dao.findAllByQuery(edgeQuery);
            if (rows.size() > maxLimit)
                throw new NopException(ERR_CODE_QUERY_LIMIT_EXCEEDED)
                        .param(ARG_LIMIT, rows.size()).param("maxLimit", maxLimit);
            for (NopResourceDependency row : rows) {
                ResourceGraphNodeDto node = nodes.get(row.getFromPath());
                if (node == null) {
                    node = new ResourceGraphNodeDto();
                    node.setNodeId(row.getFromPath());
                    node.setModuleId(row.getModuleId());
                    node.setOutEdges(new ArrayList<>());
                    node.setInEdges(new ArrayList<>());
                    nodes.put(row.getFromPath(), node);
                }
                node.getOutEdges().add(mapRow(row));
            }
        }

        // 跨模块入边：toPath 落在本页节点上的边（有界：复用同一 limit 包络）
        if (!nodes.isEmpty()) {
            QueryBean inQuery = new QueryBean();
            inQuery.addFilter(FilterBeans.eq("indexId", indexId));
            inQuery.addFilter(FilterBeans.in("toPath", new ArrayList<>(nodes.keySet())));
            // 只补跨分区入边：排除属于本分区（moduleId 相同 / root 分区排除非 null）的行。
            // SQL 三值逻辑：not(eq(...)) 对 null moduleId 恒 UNKNOWN，必须显式 or(isNull,...)
            inQuery.addFilter(ROOT_PARTITION.equals(moduleId)
                    ? FilterBeans.not(FilterBeans.isNull("moduleId"))
                    : FilterBeans.or(
                            FilterBeans.isNull("moduleId"),
                            FilterBeans.not(FilterBeans.eq("moduleId", moduleId))));
            inQuery.addOrderField("fromPath", false);
            inQuery.setLimit(effective);
            for (NopResourceDependency row : dao.findAllByQuery(inQuery)) {
                ResourceGraphNodeDto node = nodes.get(row.getToPath());
                if (node != null)
                    node.getInEdges().add(mapRow(row));
            }
        }

        ResourceGraphPageDto page = new ResourceGraphPageDto();
        page.setModuleId(moduleId);
        page.setNodes(new ArrayList<>(nodes.values()));
        // 游标按节点序推进：本页最后节点的 fromPath（页尾节点全部出边已在本页返回，
        // gt 推进不丢边——F-nop-code-service-02 修复）
        page.setNextCursor(hasMore && !nodePaths.isEmpty()
                ? nodePaths.get(nodePaths.size() - 1) : null);
        return page;
    }

    /**
     * WI13 节点全息卡数据（plan 2637 Phase 1，设计 §5「节点字段全息卡」）：
     * 相邻边（正/反向，各自有界）+ 该 filePath 下的模型符号树（直查 NopCodeSymbol
     * 实体——store 仅 persist 无查询 API，plan 2637 审查裁定 ①）。包络纪律同 getResourceDeps。
     */
    @BizQuery
    @Auth(roles = "admin")
    public ResourceNodeDetailDto getResourceNodeDetail(@io.nop.api.core.annotations.core.Name("indexId") String indexId,
                                                       @io.nop.api.core.annotations.core.Name("path") String path,
                                                       @io.nop.api.core.annotations.core.Name("limit") Integer limit) {
        requireIndex(indexId);
        if (path == null || path.isEmpty())
            throw new NopException(NopCodeErrors.ERR_CODE_INVALID_PATH)
                    .param(NopCodeErrors.ARG_PATH, path);
        int effective = requirePositiveLimit(limit);

        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        QueryBean outQuery = new QueryBean();
        outQuery.addFilter(FilterBeans.eq("indexId", indexId));
        outQuery.addFilter(FilterBeans.eq("fromPath", path));
        outQuery.addOrderField("toPath", false);
        outQuery.setLimit(effective);

        QueryBean inQuery = new QueryBean();
        inQuery.addFilter(FilterBeans.eq("indexId", indexId));
        inQuery.addFilter(FilterBeans.eq("toPath", path));
        inQuery.addOrderField("fromPath", false);
        inQuery.setLimit(effective);

        // 模型符号树：XDSL_META 的 FIELD 子节点 / ORM_ENTITY 的 ORM_FIELD 等（WI4 落库）。
        // WI16/plan 2641：精确匹配 filePath 或 qualifiedName（不依赖 scheme 前缀；外部节点
        // 以 qualifiedName=node id 命中），有界、按符号 id 去重，并暴露 fieldType（节点类型）。
        QueryBean symQuery = new QueryBean();
        symQuery.addFilter(FilterBeans.eq("indexId", indexId));
        symQuery.addFilter(FilterBeans.or(
                FilterBeans.eq("filePath", path),
                FilterBeans.eq("qualifiedName", path)));
        symQuery.addOrderField("qualifiedName", false);
        symQuery.setLimit(effective);
        Map<String, Map<String, Object>> symbolById = new java.util.LinkedHashMap<>();
        for (io.nop.code.dao.entity.NopCodeSymbol sym
                : daoProvider.daoFor(io.nop.code.dao.entity.NopCodeSymbol.class).findAllByQuery(symQuery)) {
            if (symbolById.containsKey(sym.getId()))
                continue;
            Map<String, Object> item = new HashMap<>();
            item.put("id", sym.getId());
            item.put("qualifiedName", sym.getQualifiedName());
            item.put("kind", sym.getKind());
            item.put("name", sym.getName());
            item.put("parentId", sym.getParentId());
            item.put("fieldType", sym.getFieldType());
            symbolById.put(sym.getId(), item);
        }
        List<Map<String, Object>> symbols = new ArrayList<>(symbolById.values());

        ResourceNodeDetailDto detail = new ResourceNodeDetailDto();
        detail.setPath(path);
        detail.setOutEdges(map(dao.findAllByQuery(outQuery)));
        detail.setInEdges(map(dao.findAllByQuery(inQuery)));
        detail.setSymbols(symbols);
        return detail;
    }

    /**
     * WI14 Delta 覆盖矩阵（plan 2638 Phase 1，对标外部分析仓的数据耦合矩阵）：
     * DELTA_OVERRIDE 边按 toPath（basePath）聚合行，order by toPath（行界+total 语义
     * 确定性，plan 2638 审查 ②）。行界 = distinct toPath ≤ limit；total = 覆盖边总数
     * （countByQuery，只报数字不吐超出数据）。
     * 注意：edgeType 用 service 层字面量 "DELTA_OVERRIDE"（与 getDeltaOverrides 一致）；
     * 禁止引用生成的 _NopCodeDaoConstants.EDGE_TYPE_DELTA_OVERRIDE——陈旧字典发散值 "10"
     * （plan 2638 审查 ①）。
     */
    @BizQuery
    @Auth(roles = "admin")
    public Map<String, Object> getDeltaMatrix(@io.nop.api.core.annotations.core.Name("indexId") String indexId,
                                              @io.nop.api.core.annotations.core.Name("limit") Integer limit) {
        requireIndex(indexId);
        int effective = requirePositiveLimit(limit);

        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        QueryBean rawQuery = new QueryBean();
        rawQuery.addFilter(FilterBeans.eq("indexId", indexId));
        rawQuery.addFilter(FilterBeans.eq("edgeType", "DELTA_OVERRIDE"));
        long total = dao.countByQuery(rawQuery);

        // distinct basePath（toPath），有序有界
        QueryBean pathQuery = new QueryBean();
        pathQuery.addFilter(FilterBeans.eq("indexId", indexId));
        pathQuery.addFilter(FilterBeans.eq("edgeType", "DELTA_OVERRIDE"));
        pathQuery.addField(io.nop.api.core.beans.query.QueryFieldBean.forField("toPath"));
        pathQuery.setDistinct(true);
        pathQuery.addOrderField("toPath", false);
        pathQuery.setLimit(effective);
        List<String> basePaths = new ArrayList<>();
        for (NopResourceDependency row : dao.findAllByQuery(pathQuery))
            basePaths.add(row.getToPath());

        // 行内覆盖明细（层数自然有界，上限仍受 maxLimit 保护）
        List<Map<String, Object>> rows = new ArrayList<>();
        int returnedEdgeCount = 0;
        if (!basePaths.isEmpty()) {
            QueryBean edgeQuery = new QueryBean();
            edgeQuery.addFilter(FilterBeans.eq("indexId", indexId));
            edgeQuery.addFilter(FilterBeans.eq("edgeType", "DELTA_OVERRIDE"));
            edgeQuery.addFilter(FilterBeans.in("toPath", basePaths));
            edgeQuery.addOrderField("toPath", false);
            edgeQuery.addOrderField("layerPriority", false);
            edgeQuery.setLimit(maxLimit);
            java.util.LinkedHashMap<String, Map<String, Object>> byPath = new java.util.LinkedHashMap<>();
            for (NopResourceDependency e : dao.findAllByQuery(edgeQuery)) {
                Map<String, Object> row = byPath.computeIfAbsent(e.getToPath(), k -> {
                    Map<String, Object> r = new HashMap<>();
                    r.put("basePath", k);
                    r.put("overrides", new ArrayList<Map<String, Object>>());
                    return r;
                });
                Map<String, Object> ov = new HashMap<>();
                ov.put("layer", e.getDeltaLayer());
                ov.put("layerPriority", e.getLayerPriority());
                ov.put("fromPath", e.getFromPath());
                ov.put("resolved", e.getResolved());
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> list = (List<Map<String, Object>>) row.get("overrides");
                list.add(ov);
                returnedEdgeCount++;
                byPath.put(e.getToPath(), row);
            }
            // 保持 toPath 升序输出
            for (String p : basePaths) {
                Map<String, Object> r = byPath.get(p);
                if (r != null)
                    rows.add(r);
            }
        }

        Map<String, Object> out = new HashMap<>();
        out.put("rows", rows);
        out.put("total", total);
        // F-nop-code-service-13：明细以 maxLimit 截断时不再静默——显式披露 truncated 标志
        out.put("truncated", returnedEdgeCount < total);
        return out;
    }

    /**
     * WI17 内容寻址证据清单（plan 2642，设计 evidence-blob-alignment-design.md）：
     * manifestSha256 = 规范化序列化（排序键+UTF-8+无空白，审查 ③钉死跨 JDK 稳定）后哈希；
     * sources.subHash 按 extractorId 分组，载荷 = fromPath/toPath/edgeType/deltaLayer/
     * moduleId/resolved（审查 ①：5 列唯一键对齐，防重复对删一不减哈希），仅 resolved=true
     * 边（审查 ②：load-failure 组 resolved=false 不入 sources，经 getGraphGaps 披露）。
     * 空图（graphFingerprint=null）不 fail——null-payload 常量哈希。三态判定
     * absent/matched/stale 由外部锚点消费方（nop-app-kms）实现（successor ownership）。
     */
    @BizQuery
    @Auth(roles = "admin")
    public Map<String, Object> getEvidenceManifest(@io.nop.api.core.annotations.core.Name("indexId") String indexId) {
        requireIndex(indexId);
        io.nop.code.dao.entity.NopCodeIndex index =
                daoProvider.daoFor(io.nop.code.dao.entity.NopCodeIndex.class).getEntityById(indexId);

        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        QueryBean q = new QueryBean();
        q.addFilter(FilterBeans.eq("indexId", indexId));
        q.addFilter(FilterBeans.eq("resolved", true));
        q.addOrderField("extractorId", false);
        q.addOrderField("fromPath", false);
        q.addOrderField("toPath", false);
        q.addOrderField("edgeType", false);
        q.addOrderField("deltaLayer", false);
        q.addOrderField("moduleId", false);
        List<NopResourceDependency> rows = dao.findAllByQuery(q);

        // 按 extractorId 稳定分组（TreeMap 键排序）
        java.util.TreeMap<String, List<NopResourceDependency>> byExtractor = new java.util.TreeMap<>();
        for (NopResourceDependency r : rows)
            byExtractor.computeIfAbsent(r.getExtractorId(), k -> new ArrayList<>()).add(r);

        StringBuilder canonical = new StringBuilder();
        canonical.append("graphFingerprint=").append(index.getGraphFingerprint()).append('\n');
        canonical.append("extractors=").append(index.getGraphExtractors()).append('\n');
        List<Map<String, Object>> sources = new ArrayList<>();
        for (Map.Entry<String, List<NopResourceDependency>> en : byExtractor.entrySet()) {
            StringBuilder sub = new StringBuilder();
            for (NopResourceDependency r : en.getValue()) {
                sub.append(r.getFromPath()).append('\u0001')
                   .append(r.getToPath()).append('\u0001')
                   .append(r.getEdgeType()).append('\u0001')
                   .append(r.getDeltaLayer()).append('\u0001')
                   .append(r.getModuleId()).append('\u0001')
                   .append(r.getResolved()).append('\n');
            }
            String subHash = io.nop.code.core.util.DigestHelper.sha256Hex(
                    sub.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)).substring(0, 64);
            Map<String, Object> src = new java.util.LinkedHashMap<>();
            src.put("extractorId", en.getKey());
            src.put("edgeCount", en.getValue().size());
            src.put("subHash", subHash);
            sources.add(src);
            canonical.append("source=").append(en.getKey()).append('\u0001')
                     .append(en.getValue().size()).append('\u0001').append(subHash).append('\n');
        }
        String manifestSha256 = io.nop.code.core.util.DigestHelper.sha256Hex(
                canonical.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)).substring(0, 64);

        Map<String, Object> out = new HashMap<>();
        out.put("graphFingerprint", index.getGraphFingerprint());
        out.put("extractors", index.getGraphExtractors());
        out.put("sources", sources);
        out.put("manifestSha256", manifestSha256);
        return out;
    }

    private void requireIndex(String indexId) {
        if (indexId == null || indexId.isEmpty())
            throw new NopException(NopCodeErrors.ERR_CODE_INDEX_NOT_FOUND).param(ARG_INDEX_ID, indexId);
        if (daoProvider.daoFor(io.nop.code.dao.entity.NopCodeIndex.class).getEntityById(indexId) == null)
            throw new NopException(NopCodeErrors.ERR_CODE_INDEX_NOT_FOUND).param(ARG_INDEX_ID, indexId);
    }

    private ResourceDependencyEdgeDto mapRow(NopResourceDependency row) {
        ResourceDependencyEdgeDto dto = new ResourceDependencyEdgeDto();
        dto.setFromPath(row.getFromPath());
        dto.setToPath(row.getToPath());
        dto.setEdgeType(row.getEdgeType());
        dto.setDeltaLayer(row.getDeltaLayer());
        dto.setLayerPriority(row.getLayerPriority());
        dto.setResolved(row.getResolved());
        dto.setHeuristic(row.getHeuristic());
        dto.setExtractorId(row.getExtractorId());
        return dto;
    }

    private QueryBean baseQuery(String indexId, String path, Integer limit) {
        if (indexId == null || indexId.isEmpty())
            throw new NopException(NopCodeErrors.ERR_CODE_INDEX_NOT_FOUND).param(ARG_INDEX_ID, indexId);
        if (path == null || path.isEmpty())
            throw new NopException(NopCodeErrors.ERR_CODE_INVALID_PATH)
                    .param(NopCodeErrors.ARG_PATH, path);
        int effective = limit == null ? DEFAULT_LIMIT : limit;
        if (effective <= 0)
            throw new NopException(ERR_CODE_INVALID_LIMIT).param(ARG_LIMIT, effective);
        if (effective > maxLimit) {
            throw new NopException(ERR_CODE_QUERY_LIMIT_EXCEEDED)
                    .param(ARG_LIMIT, effective)
                    .param("maxLimit", maxLimit);
        }
        QueryBean query = new QueryBean();
        query.addFilter(io.nop.api.core.beans.FilterBeans.eq("indexId", indexId));
        query.setLimit(effective);
        return query;
    }

    /**
     * plan 2649 Phase 1（F-nop-code-service-01）：limit<=0 统一显式拒绝——
     * DAO 分页处理器仅在 limit>0 时追加 LIMIT，0/负值会退化为无界全量返回。
     */
    private int requirePositiveLimit(Integer limit) {
        int effective = limit == null ? DEFAULT_LIMIT : limit;
        if (effective <= 0)
            throw new NopException(ERR_CODE_INVALID_LIMIT).param(ARG_LIMIT, effective);
        if (effective > maxLimit)
            throw new NopException(ERR_CODE_QUERY_LIMIT_EXCEEDED)
                    .param(ARG_LIMIT, effective).param("maxLimit", maxLimit);
        return effective;
    }

    private List<ResourceDependencyEdgeDto> map(List<NopResourceDependency> rows) {
        List<ResourceDependencyEdgeDto> out = new ArrayList<>(rows.size());
        for (NopResourceDependency row : rows) {
            ResourceDependencyEdgeDto dto = new ResourceDependencyEdgeDto();
            dto.setFromPath(row.getFromPath());
            dto.setToPath(row.getToPath());
            dto.setEdgeType(row.getEdgeType());
            dto.setDeltaLayer(row.getDeltaLayer());
            dto.setLayerPriority(row.getLayerPriority());
            dto.setResolved(row.getResolved());
            dto.setHeuristic(row.getHeuristic());
            dto.setExtractorId(row.getExtractorId());
            out.add(dto);
        }
        return out;
    }
}
