package io.nop.code.service.impl;

import io.nop.api.core.annotations.ioc.InjectValue;
import io.nop.api.core.annotations.txn.TransactionPropagation;
import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.api.core.beans.query.QueryFieldBean;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.time.CoreMetrics;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.dao.dto.ExternalStoreImportResult;
import io.nop.code.dao.entity.NopCodeFile;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopCodeSymbol;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.code.service.NopCodeErrors;
import io.nop.code.service.adapter.NopCodeModelSymbolStore;
import io.nop.code.service.graph.ResourceGraphBuilder;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.orm.IOrmSession;
import io.nop.orm.IOrmTemplate;

import jakarta.inject.Inject;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import static io.nop.code.service.NopCodeErrors.ARG_EDGE_COUNT;
import static io.nop.code.service.NopCodeErrors.ARG_FIELD;
import static io.nop.code.service.NopCodeErrors.ARG_FILE_PATH;
import static io.nop.code.service.NopCodeErrors.ARG_FORMAT_VERSION;
import static io.nop.code.service.NopCodeErrors.ARG_INDEX_ID;
import static io.nop.code.service.NopCodeErrors.ARG_LIMIT;
import static io.nop.code.service.NopCodeErrors.ARG_REASON;
import static io.nop.code.service.NopCodeErrors.ERR_CODE_IMPORT_FORMAT;
import static io.nop.code.service.NopCodeErrors.ERR_CODE_INDEX_NOT_FOUND;
import static io.nop.code.service.NopCodeErrors.ERR_CODE_RESOURCE_EDGE_COUNT_EXCEEDED;

/**
 * 外部分析仓导入器（WI16/plan 2641，设计 external-store-import-design.md）：
 * 把 CodeGraph v2 JSON 事实仓映射进统一图（NopResourceDependency + NopCodeSymbol）。
 *
 * <p>输入契约是 fixture 派生 v2 契约（真实 producer 样例/规格未验证）：{@code nodes[]}
 * 全部（含孤立与桥接节点）写为合成 store 文件下的 {@code EXTERNAL_NODE} 符号，
 * {@code edges}/{@code gaps} 写为 NopResourceDependency 行（deltaLayer=external、
 * 单一 extractorId、extData 保留原始元数据）。任何畸形、冲突或超限输入一律
 * fail-fast，零写入、旧状态不变。
 *
 * <p>幂等谓词（唯一表述）：{@code indexId = :indexId AND extractorId = 'external-import-v1'}；
 * 删除、写入、节点替换与指纹回写在同一事务内，失败全回滚。
 */
public class ExternalAnalysisStoreImporter {

    private static final Logger LOG = LoggerFactory.getLogger(ExternalAnalysisStoreImporter.class);

    public static final String EXTRACTOR_ID = "external-import-v1";
    public static final String DELTA_LAYER_EXTERNAL = "external";
    public static final String EXTERNAL_FILE_PATH = "external-store://analysis";
    public static final String FORMAT_VERSION_IMPLICIT = "2-implicit";

    private static final int MAX_PATH_LEN = 500;
    private static final int MAX_SYMBOL_NAME_LEN = 200;
    private static final int MAX_NODE_TYPE_LEN = 200;
    private static final int MAX_EDGE_TYPE_LEN = 30;
    private static final int MAX_EXT_DATA_LEN = 4096;
    private static final int MAX_SOURCE_SYSTEM_LEN = 100;
    private static final int MAX_PROVENANCE_LEN = 100;
    private static final int MAX_GAP_REASON_LEN = 200;
    private static final int MAX_BRIDGED_NODES = 100;
    private static final int SAVE_BATCH = 500;
    private static final String KEY_SEP = "\u0001";

    /**
     * 平台原生 {@code code/edge-type} 码（nop-code.orm.xml）。外部 type 规范化后命中时必须
     * fail-fast，否则外部事实会被静默并入平台类型；外部来源由 extractorId/deltaLayer 表达。
     */
    private static final Set<String> PLATFORM_NATIVE_EDGE_TYPES = Set.of(
            "DELTA_OVERRIDE", "X_EXTENDS", "INCLUDE", "IMPORT", "BIZ_REF",
            "ORM_REF", "LOADER_REF", "MODULE_DEPENDS", "FLOW");

    @Inject
    protected IDaoProvider daoProvider;

    @Inject
    protected IOrmTemplate ormTemplate;

    @Inject
    protected ITransactionTemplate transactionTemplate;

    /** 行数上限（复用资源图配置键）；非 private 以便容器注入。 */
    @InjectValue("@cfg:nop.code.resource-index.max-edges|1000000")
    protected int maxEdges;

    public ExternalStoreImportResult importStore(String indexId, String jsonPath) {
        requireIndex(indexId);

        IResource resource = VirtualFileSystem.instance()
                .getResource(ResourceDependencyIndexService.normalizeVfsPath(jsonPath));
        if (resource == null || !resource.exists())
            throw importError(jsonPath, "path", "file-not-found");

        String text;
        try {
            text = resource.readText();
        } catch (Exception e) {
            throw importError(jsonPath, "path", "read-failed").cause(e);
        }
        String sourcePath = resource.getPath();

        Object parsed;
        try {
            parsed = JsonTool.parse(text);
        } catch (Exception e) {
            throw importError(jsonPath, "root", "json-parse-failed").cause(e);
        }
        if (!(parsed instanceof Map))
            throw importError(jsonPath, "root", "not-object");
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) parsed;

        ParsedInput input = parseInput(root, jsonPath, sourcePath);
        int total = input.resolved.size() + input.gaps.size();
        if (total > maxEdges)
            throw new NopException(ERR_CODE_RESOURCE_EDGE_COUNT_EXCEEDED)
                    .param(ARG_INDEX_ID, indexId)
                    .param(ARG_EDGE_COUNT, total)
                    .param(ARG_LIMIT, maxEdges);

        return transactionTemplate.runInTransaction(null, TransactionPropagation.REQUIRED,
                txn -> ormTemplate.runInSession(session -> writeAll(indexId, input, session)));
    }

    private void requireIndex(String indexId) {
        if (indexId == null || indexId.isEmpty())
            throw new NopException(ERR_CODE_INDEX_NOT_FOUND).param(ARG_INDEX_ID, indexId);
        NopCodeIndex index = ormTemplate.runInSession(session ->
                daoProvider.daoFor(NopCodeIndex.class).getEntityById(indexId));
        if (index == null)
            throw new NopException(ERR_CODE_INDEX_NOT_FOUND).param(ARG_INDEX_ID, indexId);
    }

    // ---- validation & in-memory mapping ----

    private ParsedInput parseInput(Map<String, Object> root, String filePath, String sourcePath) {
        ParsedInput input = new ParsedInput();

        String rawSourceSystem = requireString(root.get("sourceSystem"), filePath, "sourceSystem");
        input.sourceSystem = normalizeSourceSystem(rawSourceSystem);
        if (input.sourceSystem.length() > MAX_SOURCE_SYSTEM_LEN)
            throw importError(filePath, "sourceSystem", "too-long");

        Object fv = root.get("formatVersion");
        if (fv == null) {
            LOG.warn("nop.warn.code.external-import-format-version-absent:filePath={}", filePath);
            input.formatVersion = null;
            input.effectiveFormatVersion = FORMAT_VERSION_IMPLICIT;
        } else {
            if (!(fv instanceof String))
                throw importError(filePath, "formatVersion", "not-string");
            String version = (String) fv;
            if (!isMajor2(version))
                throw importError(filePath, "formatVersion", "unsupported-major")
                        .param(ARG_FORMAT_VERSION, version);
            input.formatVersion = version;
            input.effectiveFormatVersion = version;
        }

        Object nodesObj = root.get("nodes");
        if (!(nodesObj instanceof List))
            throw importError(filePath, "nodes", nodesObj == null ? "missing" : "not-array");
        for (Object item : (List<?>) nodesObj) {
            if (!(item instanceof Map))
                throw importError(filePath, "nodes", "item-not-object");
            Map<?, ?> node = (Map<?, ?>) item;
            String id = requireString(node.get("id"), filePath, "nodes.id");
            if (id.length() > MAX_PATH_LEN)
                throw importError(filePath, "nodes.id", "too-long");
            String type = requireString(node.get("type"), filePath, "nodes.type");
            if (type.length() > MAX_NODE_TYPE_LEN)
                throw importError(filePath, "nodes.type", "too-long");
            String name = nodeName(id);
            if (name.isEmpty())
                throw importError(filePath, "nodes.id", "empty-name-segment");
            if (name.length() > MAX_SYMBOL_NAME_LEN)
                throw importError(filePath, "nodes.id", "name-too-long");
            String oldType = input.nodeTypes.putIfAbsent(id, type);
            if (oldType != null && !oldType.equals(type))
                throw importError(filePath, "nodes.id", "duplicate-id-type-conflict");
        }

        Object edgesObj = root.get("edges");
        if (!(edgesObj instanceof List))
            throw importError(filePath, "edges", edgesObj == null ? "missing" : "not-array");
        Map<String, String> rawByNormalized = new LinkedHashMap<>();
        Map<String, EdgeFact> resolvedByKey = new LinkedHashMap<>();
        for (Object item : (List<?>) edgesObj) {
            if (!(item instanceof Map))
                throw importError(filePath, "edges", "item-not-object");
            Map<?, ?> edge = (Map<?, ?>) item;
            String source = requireString(edge.get("source"), filePath, "edges.source");
            checkPathLength(source, filePath, "edges.source");
            String target = requireString(edge.get("target"), filePath, "edges.target");
            checkPathLength(target, filePath, "edges.target");
            if (!input.nodeTypes.containsKey(source))
                throw importError(filePath, "edges.source", "undeclared-endpoint");
            if (!input.nodeTypes.containsKey(target))
                throw importError(filePath, "edges.target", "undeclared-endpoint");
            String rawType = requireString(edge.get("type"), filePath, "edges.type");
            String provenance = optionalString(edge.get("provenance"), filePath, "edges.provenance",
                    MAX_PROVENANCE_LEN);
            String edgeType = normalizeEdgeType(rawType, filePath, rawByNormalized);

            EdgeFact fact = new EdgeFact(source, target, edgeType, rawType, provenance, false, null,
                    input.nodeTypes.get(source), input.nodeTypes.get(target), input.sourceSystem,
                    input.effectiveFormatVersion, sourcePath);
            fact.finish(filePath);
            mergeFact(resolvedByKey, fact, filePath, input);
        }

        Object gapsObj = root.get("gaps");
        if (gapsObj != null && !(gapsObj instanceof List))
            throw importError(filePath, "gaps", "not-array");
        Map<String, EdgeFact> gapsByKey = new LinkedHashMap<>();
        if (gapsObj != null) {
            for (Object item : (List<?>) gapsObj) {
                if (!(item instanceof Map))
                    throw importError(filePath, "gaps", "item-not-object");
                Map<?, ?> gap = (Map<?, ?>) item;
                String source = requireString(gap.get("source"), filePath, "gaps.source");
                checkPathLength(source, filePath, "gaps.source");
                String target = requireString(gap.get("target"), filePath, "gaps.target");
                checkPathLength(target, filePath, "gaps.target");
                String rawType = requireString(gap.get("type"), filePath, "gaps.type");
                String reason = optionalString(gap.get("reason"), filePath, "gaps.reason", MAX_GAP_REASON_LEN);
                String edgeType = normalizeEdgeType(rawType, filePath, rawByNormalized);

                EdgeFact fact = new EdgeFact(source, target, edgeType, rawType, null, true, reason,
                        input.nodeTypes.get(source), input.nodeTypes.get(target), input.sourceSystem,
                        input.effectiveFormatVersion, sourcePath);
                fact.finish(filePath);
                if (resolvedByKey.containsKey(fact.key))
                    throw importError(filePath, "gaps", "gap-conflicts-resolved-edge");
                mergeFact(gapsByKey, fact, filePath, input);
            }
        }

        input.resolved = new ArrayList<>(resolvedByKey.values());
        input.gaps = new ArrayList<>(gapsByKey.values());
        Set<String> referenced = new LinkedHashSet<>();
        for (EdgeFact fact : input.resolved) {
            referenced.add(fact.from);
            referenced.add(fact.to);
        }
        for (EdgeFact fact : input.gaps) {
            referenced.add(fact.from);
            referenced.add(fact.to);
        }
        for (String nodeId : input.nodeTypes.keySet()) {
            if (!referenced.contains(nodeId))
                input.isolatedNodes++;
        }
        return input;
    }

    private void mergeFact(Map<String, EdgeFact> byKey, EdgeFact fact, String filePath, ParsedInput input) {
        EdgeFact old = byKey.get(fact.key);
        if (old == null) {
            byKey.put(fact.key, fact);
        } else if (old.samePayload(fact)) {
            input.dedupedEdges++;
        } else {
            throw importError(filePath, "edges", "duplicate-key-payload-conflict");
        }
    }

    private String normalizeEdgeType(String rawType, String filePath, Map<String, String> rawByNormalized) {
        String upper = rawType.toUpperCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(upper.length());
        boolean lastUnderscore = false;
        for (int i = 0; i < upper.length(); i++) {
            char c = upper.charAt(i);
            boolean alnum = (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
            if (alnum) {
                sb.append(c);
                lastUnderscore = false;
            } else if (!lastUnderscore && sb.length() > 0) {
                sb.append('_');
                lastUnderscore = true;
            }
        }
        String normalized = sb.toString();
        while (normalized.endsWith("_"))
            normalized = normalized.substring(0, normalized.length() - 1);
        if (normalized.isEmpty())
            throw importError(filePath, "edges.type", "empty-after-normalization");
        if (normalized.length() > MAX_EDGE_TYPE_LEN)
            throw importError(filePath, "edges.type", "edge-type-too-long");
        if (PLATFORM_NATIVE_EDGE_TYPES.contains(normalized))
            throw importError(filePath, "edges.type", "native-edge-type-collision");
        String oldRaw = rawByNormalized.putIfAbsent(normalized, rawType);
        if (oldRaw != null && !oldRaw.equals(rawType))
            throw importError(filePath, "edges.type", "normalized-type-conflict");
        return normalized;
    }

    // ---- transactional write ----

    private ExternalStoreImportResult writeAll(String indexId, ParsedInput input, IOrmSession session) {
        IEntityDao<NopCodeIndex> indexDao = daoProvider.daoFor(NopCodeIndex.class);
        IEntityDao<NopResourceDependency> depDao = daoProvider.daoFor(NopResourceDependency.class);
        IEntityDao<NopCodeSymbol> symDao = daoProvider.daoFor(NopCodeSymbol.class);
        IEntityDao<NopCodeFile> fileDao = daoProvider.daoFor(NopCodeFile.class);

        // 桥接检测必须先于旧外部符号删除（第二次导入不因自身符号而扩大桥接集合）
        Set<String> platformIds = loadPlatformIds(indexId);
        List<ExternalStoreImportResult.BridgedNode> bridgedNodes = new ArrayList<>();
        int bridgedNodeCount = 0;
        for (String nodeId : new TreeSet<>(input.nodeTypes.keySet())) {
            if (!platformIds.contains(nodeId))
                continue;
            bridgedNodeCount++;
            if (bridgedNodes.size() < MAX_BRIDGED_NODES)
                bridgedNodes.add(new ExternalStoreImportResult.BridgedNode(nodeId,
                        input.nodeTypes.get(nodeId), loadPlatformKinds(indexId, nodeId)));
        }

        // 幂等谓词（唯一表述）
        QueryBean delEdges = new QueryBean();
        delEdges.addFilter(FilterBeans.eq("indexId", indexId));
        delEdges.addFilter(FilterBeans.eq("extractorId", EXTRACTOR_ID));
        depDao.deleteByQuery(delEdges);

        String fileId = NopCodeModelSymbolStore.modelFileId(indexId, EXTERNAL_FILE_PATH);
        NopCodeFile file = fileDao.getEntityById(fileId);
        if (file == null) {
            file = (NopCodeFile) ormTemplate.newEntity(NopCodeFile.class.getName());
            file.setId(fileId);
            file.setIndexId(indexId);
            file.setFilePath(EXTERNAL_FILE_PATH);
            fileDao.saveEntity(file);
        }
        QueryBean delSymbols = new QueryBean();
        delSymbols.addFilter(FilterBeans.eq("fileId", fileId));
        symDao.deleteByQuery(delSymbols);
        // 批量删除不清理一级缓存：桥接检测可能已把旧外部符号载入 session，
        // 不 evict 会让同主键重写报 save-entity-replace-existing-entity。
        session.evictAll(NopCodeSymbol.class.getName());

        for (Map.Entry<String, String> node : input.nodeTypes.entrySet()) {
            NopCodeSymbol symbol = (NopCodeSymbol) ormTemplate.newEntity(NopCodeSymbol.class.getName());
            symbol.setId(NopCodeModelSymbolStore.symbolId(indexId, EXTERNAL_FILE_PATH, node.getKey()));
            symbol.setIndexId(indexId);
            symbol.setFileId(fileId);
            symbol.setKind(CodeSymbolKind.EXTERNAL_NODE.name());
            symbol.setName(nodeName(node.getKey()));
            symbol.setQualifiedName(node.getKey());
            symbol.setFieldType(node.getValue());
            symbol.setFilePath(EXTERNAL_FILE_PATH);
            symDao.saveEntity(symbol);
        }

        Timestamp now = new Timestamp(CoreMetrics.currentTimeMillis());
        int saved = 0;
        for (EdgeFact fact : input.resolved) {
            depDao.saveEntity(toRow(indexId, fact, now));
            if (++saved % SAVE_BATCH == 0)
                session.flush();
        }
        for (EdgeFact fact : input.gaps) {
            depDao.saveEntity(toRow(indexId, fact, now));
            if (++saved % SAVE_BATCH == 0)
                session.flush();
        }
        session.flush();
        session.evictAll(NopResourceDependency.class.getName());

        // 指纹单一实现：全量 resolved 边重算并同事务回写
        ResourceGraphBuilder.refreshIndexFingerprint(daoProvider, ormTemplate, indexId);

        ExternalStoreImportResult result = new ExternalStoreImportResult();
        result.setImported(input.resolved.size());
        result.setGapEdges(input.gaps.size());
        result.setIsolatedNodes(input.isolatedNodes);
        result.setDedupedEdges(input.dedupedEdges);
        result.setBridgedNodes(bridgedNodes);
        result.setBridgedNodeCount(bridgedNodeCount);
        result.setFormatVersion(input.formatVersion);
        result.setSourceSystem(input.sourceSystem);
        return result;
    }

    private NopResourceDependency toRow(String indexId, EdgeFact fact, Timestamp now) {
        NopResourceDependency row = (NopResourceDependency)
                ormTemplate.newEntity(NopResourceDependency.class.getName());
        row.setIndexId(indexId);
        row.setFromPath(fact.from);
        row.setToPath(fact.to);
        row.setEdgeType(fact.edgeType);
        row.setDeltaLayer(DELTA_LAYER_EXTERNAL);
        row.setLayerPriority(0);
        row.setModuleId("external/" + fact.sourceSystem);
        row.setResolved(!fact.gap);
        row.setHeuristic(fact.heuristic);
        row.setExtractorId(EXTRACTOR_ID);
        row.setVersion(1);
        row.setExtData(fact.extData);
        row.setCreateTime(now);
        row.setUpdateTime(now);
        return row;
    }

    private Set<String> loadPlatformIds(String indexId) {
        Set<String> ids = new LinkedHashSet<>();
        IEntityDao<NopResourceDependency> depDao = daoProvider.daoFor(NopResourceDependency.class);
        QueryBean edgeQuery = new QueryBean();
        edgeQuery.addFilter(FilterBeans.eq("indexId", indexId));
        edgeQuery.addFilter(FilterBeans.or(
                FilterBeans.isNull("deltaLayer"),
                FilterBeans.not(FilterBeans.eq("deltaLayer", DELTA_LAYER_EXTERNAL))));
        edgeQuery.addField(QueryFieldBean.forField("fromPath"));
        edgeQuery.addField(QueryFieldBean.forField("toPath"));
        for (NopResourceDependency row : depDao.findAllByQuery(edgeQuery)) {
            if (row.getFromPath() != null)
                ids.add(row.getFromPath());
            if (row.getToPath() != null)
                ids.add(row.getToPath());
        }

        QueryBean symbolQuery = new QueryBean();
        symbolQuery.addFilter(FilterBeans.eq("indexId", indexId));
        symbolQuery.addFilter(FilterBeans.or(FilterBeans.isNull("filePath"),
                FilterBeans.not(FilterBeans.eq("filePath", EXTERNAL_FILE_PATH))));
        symbolQuery.addField(QueryFieldBean.forField("filePath"));
        symbolQuery.addField(QueryFieldBean.forField("qualifiedName"));
        for (NopCodeSymbol symbol : daoProvider.daoFor(NopCodeSymbol.class).findAllByQuery(symbolQuery)) {
            if (symbol.getFilePath() != null)
                ids.add(symbol.getFilePath());
            if (symbol.getQualifiedName() != null)
                ids.add(symbol.getQualifiedName());
        }
        return ids;
    }

    private List<String> loadPlatformKinds(String indexId, String nodeId) {
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        query.addFilter(FilterBeans.or(FilterBeans.eq("filePath", nodeId),
                FilterBeans.eq("qualifiedName", nodeId)));
        Set<String> kinds = new TreeSet<>();
        for (NopCodeSymbol symbol : daoProvider.daoFor(NopCodeSymbol.class).findAllByQuery(query)) {
            if (!EXTERNAL_FILE_PATH.equals(symbol.getFilePath()) && symbol.getKind() != null)
                kinds.add(symbol.getKind());
        }
        return new ArrayList<>(kinds);
    }

    // ---- helpers ----

    private NopException importError(String filePath, String field, String reason) {
        return new NopException(ERR_CODE_IMPORT_FORMAT)
                .param(ARG_FILE_PATH, filePath)
                .param(ARG_FIELD, field)
                .param(ARG_REASON, reason);
    }

    private void checkPathLength(String path, String filePath, String field) {
        if (path.length() > MAX_PATH_LEN)
            throw importError(filePath, field, "too-long");
    }

    private String requireString(Object value, String filePath, String field) {
        if (!(value instanceof String))
            throw importError(filePath, field, value == null ? "missing" : "not-string");
        String text = (String) value;
        if (text.isEmpty())
            throw importError(filePath, field, "empty");
        return text;
    }

    private String optionalString(Object value, String filePath, String field, int maxLen) {
        if (value == null)
            return null;
        if (!(value instanceof String))
            throw importError(filePath, field, "not-string");
        String text = (String) value;
        if (text.length() > maxLen)
            throw importError(filePath, field, "too-long");
        return text;
    }

    static boolean isMajor2(String version) {
        int dot = version.indexOf('.');
        String major = dot < 0 ? version : version.substring(0, dot);
        return "2".equals(major);
    }

    static String normalizeSourceSystem(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean allowed = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
            sb.append(allowed ? c : '_');
        }
        return sb.toString();
    }

    static String nodeName(String id) {
        String[] parts = id.split("/");
        for (int i = parts.length - 1; i >= 0; i--) {
            if (!parts[i].isEmpty())
                return parts[i];
        }
        return "";
    }

    static boolean isHeuristicProvenance(String provenance) {
        if (provenance == null)
            return false;
        String p = provenance.toUpperCase(Locale.ROOT);
        return p.equals("HEURISTIC") || p.equals("INFERRED") || p.equals("APPROXIMATE");
    }

    static final class ParsedInput {
        String sourceSystem;
        String formatVersion;
        String effectiveFormatVersion;
        Map<String, String> nodeTypes = new LinkedHashMap<>();
        List<EdgeFact> resolved;
        List<EdgeFact> gaps;
        int dedupedEdges;
        int isolatedNodes;
    }

    static final class EdgeFact {
        final String from;
        final String to;
        final String edgeType;
        final String edgeTypeRaw;
        final String provenance;
        final boolean gap;
        final String gapReason;
        final String sourceType;
        final String targetType;
        final String sourceSystem;
        final String effectiveFormatVersion;
        final String sourcePath;
        final boolean heuristic;
        final String key;
        String extData;

        EdgeFact(String from, String to, String edgeType, String edgeTypeRaw, String provenance,
                 boolean gap, String gapReason, String sourceType, String targetType,
                 String sourceSystem, String effectiveFormatVersion, String sourcePath) {
            this.from = from;
            this.to = to;
            this.edgeType = edgeType;
            this.edgeTypeRaw = edgeTypeRaw;
            this.provenance = provenance;
            this.gap = gap;
            this.gapReason = gapReason;
            this.sourceType = sourceType;
            this.targetType = targetType;
            this.sourceSystem = sourceSystem;
            this.effectiveFormatVersion = effectiveFormatVersion;
            this.sourcePath = sourcePath;
            this.heuristic = !gap && isHeuristicProvenance(provenance);
            this.key = String.join(KEY_SEP, from, to, edgeType, DELTA_LAYER_EXTERNAL);
        }

        void finish(String filePath) {
            Map<String, Object> ext = new LinkedHashMap<>();
            ext.put("edgeTypeRaw", edgeTypeRaw);
            ext.put("provenance", provenance);
            ext.put("sourceType", sourceType);
            ext.put("targetType", targetType);
            ext.put("formatVersion", effectiveFormatVersion);
            ext.put("sourceSystem", sourceSystem);
            ext.put("sourcePath", sourcePath);
            if (gap)
                ext.put("gapReason", gapReason);
            extData = JsonTool.stringify(ext);
            if (extData.length() > MAX_EXT_DATA_LEN)
                throw new NopException(ERR_CODE_IMPORT_FORMAT)
                        .param(ARG_FILE_PATH, filePath)
                        .param(ARG_FIELD, gap ? "gaps" : "edges")
                        .param(ARG_REASON, "ext-data-too-large");
        }

        boolean samePayload(EdgeFact other) {
            return edgeTypeRaw.equals(other.edgeTypeRaw)
                    && Objects.equals(provenance, other.provenance)
                    && Objects.equals(gapReason, other.gapReason)
                    && Objects.equals(sourceType, other.sourceType)
                    && Objects.equals(targetType, other.targetType);
        }
    }
}
