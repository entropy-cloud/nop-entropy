package io.nop.code.service.impl.graph;

import io.nop.api.core.annotations.ioc.InjectValue;
import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.api.core.exceptions.NopException;
import io.nop.code.api.dto.ExportOptions;
import io.nop.code.api.dto.ExportResultDTO;
import io.nop.code.api.dto.ExportStatsDTO;
import io.nop.code.dao.entity.NopCodeAnnotationUsage;
import io.nop.code.dao.entity.NopCodeCall;
import io.nop.code.dao.entity.NopCodeDataFlow;
import io.nop.code.dao.entity.NopCodeDependency;
import io.nop.code.dao.entity.NopCodeFile;
import io.nop.code.dao.entity.NopCodeFlow;
import io.nop.code.dao.entity.NopCodeIndex;
import io.nop.code.dao.entity.NopCodeInheritance;
import io.nop.code.dao.entity.NopCodeSemanticEdge;
import io.nop.code.dao.entity.NopCodeSymbol;
import io.nop.code.dao.entity.NopCodeUnresolvedRef;
import io.nop.code.dao.entity.NopCodeUsage;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.core.lang.json.JsonTool;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.orm.model.IEntityModel;

import jakarta.inject.Inject;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static io.nop.code.service.NopCodeErrors.ERR_CODE_EXPORT_ARTIFACT_ROOT_MISSING;
import static io.nop.code.service.NopCodeErrors.ERR_CODE_EXPORT_PAYLOAD_TOO_LARGE;
import static io.nop.code.service.NopCodeErrors.ERR_CODE_EXPORT_UNKNOWN_COLLECTION;

/**
 * 整索引导出器。字段白名单逐列锚定 ORM 实体列（index-export-design.md §3.3），
 * 直接序列化被禁止——白名单外的字段（modifiers 位标志 / raw 中间串 / extData / sourceCode）
 * 只有 debug=true 才导出。白名单依赖模型扩展的字段（isExported/isAsync/typeParameters/confidence）
 * 按实体能力集裁剪：实体缺该列时导出器跳过，不导出恒 null 列。
 */
public class CodeIndexExporter implements io.nop.code.service.graph.ICodeIndexExporter {
    private static final Logger LOG = LoggerFactory.getLogger(CodeIndexExporter.class);

    public static final String FORMAT_NAME = "nop-code-export";

    public static final Set<String> ALL_COLLECTIONS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "files", "symbols", "calls", "inheritances", "annotationUsages", "usages",
            "dependencies", "semanticEdges", "routes", "flows", "dataFlows", "unresolvedRefs",
            "resourceDependencies")));

    /** 单 JSON 模式的估算字节上限：超限拒绝并提示 split（防静默 OOM） */
    private static final long DEFAULT_SINGLE_JSON_MAX_BYTES = 256L * 1024 * 1024;

    // Nop IoC 不支持 private 字段注入：一律 protected
    @Inject
    protected IDaoProvider daoProvider;

    @InjectValue("@cfg:nop.code.export.artifact-root|")
    protected String artifactRoot;

    @InjectValue("@cfg:nop.code.export.single-json-max-bytes|" + DEFAULT_SINGLE_JSON_MAX_BYTES)
    protected long singleJsonMaxBytes;

    public void setDaoProvider(IDaoProvider daoProvider) {
        this.daoProvider = daoProvider;
    }

    public void setArtifactRoot(String artifactRoot) {
        this.artifactRoot = artifactRoot;
    }

    public void setSingleJsonMaxBytes(long singleJsonMaxBytes) {
        this.singleJsonMaxBytes = singleJsonMaxBytes;
    }

    @Override
    public ExportResultDTO exportIndex(String indexId, ExportOptions options) {
        if (options == null)
            options = new ExportOptions();
        Set<String> collections = resolveCollections(options.getCollections());
        if (!options.isIncludeSemanticEdges()) {
            collections.remove("semanticEdges");
        }
        long start = System.currentTimeMillis();

        ExportResultDTO out = new ExportResultDTO();
        out.setFormatVersion(FORMAT_VERSION);
        out.setIndexId(indexId);
        ExportStatsDTO stats = new ExportStatsDTO();

        Map<String, List<Map<String, Object>>> data = new LinkedHashMap<>();
        for (String collection : ALL_COLLECTIONS) {
            if (!collections.contains(collection))
                continue;
            data.put(collection, loadCollection(indexId, collection, options.isDebug()));
        }

        if (options.isSplit()) {
            if (artifactRoot == null || artifactRoot.isEmpty()) {
                throw new NopException(ERR_CODE_EXPORT_ARTIFACT_ROOT_MISSING);
            }
            Path dir = Paths.get(artifactRoot, indexId + "-" + System.currentTimeMillis());
            try {
                Files.createDirectories(dir);
            } catch (IOException e) {
                throw new NopException(ERR_CODE_EXPORT_ARTIFACT_ROOT_MISSING).cause(e);
            }
            writeManifest(dir, indexId, data, stats);
            out.setArtifactDir(dir.toString());
        } else {
            Map<String, Object> root = buildRoot(indexId, data);
            String json = JsonTool.stringify(root);
            // plan 2649 Phase 2（F-nop-code-service-09 裁定）：上限按 UTF-8 字节计
            // （length() 是 UTF-16 字符数，多字节内容实际字节可达 3 倍；流式写出为后续项）
            int byteLength = json.getBytes(StandardCharsets.UTF_8).length;
            if (byteLength > singleJsonMaxBytes) {
                throw new NopException(ERR_CODE_EXPORT_PAYLOAD_TOO_LARGE)
                        .param("indexId", indexId)
                        .param("bytes", byteLength);
            }
            out.setSingleJson(json);
        }

        stats.setTotalMs(System.currentTimeMillis() - start);
        out.setStats(stats);
        return out;
    }

    private Set<String> resolveCollections(List<String> requested) {
        if (requested == null || requested.isEmpty())
            return new LinkedHashSet<>(ALL_COLLECTIONS);
        Set<String> result = new LinkedHashSet<>();
        for (String name : requested) {
            if (!ALL_COLLECTIONS.contains(name)) {
                throw new NopException(ERR_CODE_EXPORT_UNKNOWN_COLLECTION)
                        .param("collection", name);
            }
            result.add(name);
        }
        return result;
    }

    private Map<String, Object> buildRoot(String indexId, Map<String, List<Map<String, Object>>> data) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", FORMAT_NAME);
        root.put("formatVersion", FORMAT_VERSION);
        root.put("indexId", indexId);
        // exportedAt 不入导出体：确定性契约（同 indexId 两次导出字节级一致）
        for (Map.Entry<String, List<Map<String, Object>>> entry : data.entrySet()) {
            root.put(entry.getKey(), entry.getValue());
        }
        return root;
    }

    private void writeManifest(Path dir, String indexId, Map<String, List<Map<String, Object>>> data,
                               ExportStatsDTO stats) {
        try {
            Map<String, Object> manifest = new LinkedHashMap<>();
            manifest.put("format", FORMAT_NAME);
            manifest.put("formatVersion", FORMAT_VERSION);
            manifest.put("indexId", indexId);
            // manifest 同样不含时间戳，保证 split 模式确定性
            Map<String, Object> filesInfo = new LinkedHashMap<>();
            for (Map.Entry<String, List<Map<String, Object>>> entry : data.entrySet()) {
                String fileName = entry.getKey() + ".ndjson";
                Path file = dir.resolve(fileName);
                try (java.io.BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                    for (Map<String, Object> row : entry.getValue()) {
                        writer.write(JsonTool.stringify(row));
                        writer.write("\n");
                    }
                }
                stats.getRowCount().put(entry.getKey(), entry.getValue().size());
                stats.getFiles().put(entry.getKey(), fileName);
                Map<String, Object> info = new LinkedHashMap<>();
                info.put("file", fileName);
                info.put("rows", entry.getValue().size());
                filesInfo.put(entry.getKey(), info);
            }
            manifest.put("collections", filesInfo);
            Files.writeString(dir.resolve("manifest.json"), JsonTool.stringify(manifest), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new NopException(ERR_CODE_EXPORT_ARTIFACT_ROOT_MISSING).cause(e);
        }
    }

    // ===== 集合加载（每集合：白名单映射 + 稳定排序）=====

    private Map<String, String> loadSymbolQnMap(String indexId) {
        IEntityDao<NopCodeSymbol> dao = daoProvider.daoFor(NopCodeSymbol.class);
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        Map<String, String> out = new LinkedHashMap<>();
        for (NopCodeSymbol row : dao.findAllByQuery(query)) {
            if (row.getQualifiedName() != null) {
                out.put(row.getId(), row.getQualifiedName());
            }
        }
        return out;
    }

    private List<Map<String, Object>> loadCollection(String indexId, String collection, boolean debug) {
        // plan 2649 Phase 2（F-nop-code-service-08）：qn 映射为本次导出调用的局部状态，
        // 经参数传递——单例 Bean 不得用可变实例字段在并发导出间传递状态
        Map<String, String> symbolQnById =
                ("inheritances".equals(collection) || "annotationUsages".equals(collection) || "routes".equals(collection))
                        ? loadSymbolQnMap(indexId)
                        : Collections.emptyMap();
        switch (collection) {
            case "files":
                return loadEntities(NopCodeFile.class, indexId, "filePath", e -> fileRow(e, debug));
            case "symbols":
                return loadEntities(NopCodeSymbol.class, indexId, "qualifiedName", e -> symbolRow(e, debug));
            case "calls":
                return loadEntities(NopCodeCall.class, indexId, "id", e -> callRow(e));
            case "inheritances":
                return loadEntities(NopCodeInheritance.class, indexId, "id", e -> inheritanceRow(e, symbolQnById));
            case "annotationUsages":
                return loadEntities(NopCodeAnnotationUsage.class, indexId, "id", e -> annotationRow(e, symbolQnById));
            case "usages":
                return loadEntities(NopCodeUsage.class, indexId, "id", e -> usageRow(e));
            case "dependencies":
                return loadEntities(NopCodeDependency.class, indexId, "sourceFilePath", e -> dependencyRow(e));
            case "resourceDependencies":
                // WI1 (roadmap deep-analysis): 资源依赖边导出（fromPath 排序保证稳定输出）
                return loadEntities(NopResourceDependency.class, indexId, "fromPath", e -> resourceDependencyRow(e));
            case "semanticEdges":
                return loadEntities(NopCodeSemanticEdge.class, indexId, "id", e -> semanticRow(e));
            case "flows":
                return loadEntities(NopCodeFlow.class, indexId, "id", e -> flowRow(e));
            case "dataFlows":
                return loadEntities(NopCodeDataFlow.class, indexId, "id", e -> dataFlowRow(e));
            case "unresolvedRefs":
                return loadEntities(NopCodeUnresolvedRef.class, indexId, "id", e -> unresolvedRow(e));
            case "routes":
                return loadRoutes(indexId, symbolQnById);
            default:
                throw new NopException(ERR_CODE_EXPORT_UNKNOWN_COLLECTION).param("collection", collection);
        }
    }

    private <T extends io.nop.dao.api.IDaoEntity> List<Map<String, Object>> loadEntities(Class<T> entityClass, String indexId, String orderBy,
                                                       Function<T, Map<String, Object>> mapper) {
        IEntityDao<T> dao = daoProvider.daoFor(entityClass);
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        if (orderBy != null) {
            query.addOrderField(orderBy, false);
            query.addOrderField("id", false);
        }
        List<T> rows = dao.findAllByQuery(query);
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (T row : rows) {
            Map<String, Object> mapped = mapper.apply(row);
            if (mapped != null)
                out.add(mapped);
        }
        return out;
    }

    private Map<String, Object> fileRow(NopCodeFile e, boolean debug) {
        Map<String, Object> row = base();
        row.put("id", e.getId());
        row.put("filePath", e.getFilePath());
        row.put("language", e.getLanguage());
        row.put("lineCount", e.getLineCount());
        row.put("fileHash", e.getFileHash());
        row.put("packageName", e.getPackageName());
        if (debug) {
            row.put("sourceCode", e.getSourceCode());
            row.put("imports", e.getImports());
            row.put("lastModified", e.getLastModified());
            row.put("fileSize", e.getFileSize());
        }
        return row;
    }

    private Map<String, Object> symbolRow(NopCodeSymbol e, boolean debug) {
        Map<String, Object> row = base();
        row.put("id", e.getId());
        // identity contract for consumers: read these fields, never parse the id
        row.put("symbolId", e.getId());
        row.put("indexId", e.getIndexId());
        row.put("symbolKey", e.getSymbolKey());
        row.put("keyVersion", e.getSymbolKeyVersion());
        row.put("kind", e.getKind());
        row.put("name", e.getName());
        row.put("qualifiedName", e.getQualifiedName());
        row.put("accessModifier", e.getAccessModifier());
        row.put("deprecated", e.getDeprecated());
        row.put("documentation", e.getDocumentation());
        row.put("line", e.getLine());
        row.put("column", e.getColumn());
        row.put("endLine", e.getEndLine());
        row.put("endColumn", e.getEndColumn());
        row.put("parentId", e.getParentId());
        row.put("declaringSymbolId", e.getDeclaringSymbolId());
        row.put("superClassName", e.getSuperClassName());
        row.put("signature", e.getSignature());
        row.put("returnType", e.getReturnType());
        row.put("fieldType", e.getFieldType());
        row.put("filePath", e.getFilePath());
        row.put("language", e.getLanguage());
        putIfEntityHasGetter(row, e, "usageCount");
        putIfEntityHas(row, "isExported", () -> e.getIsExported());
        putIfEntityHas(row, "isAsync", () -> e.getIsAsync());
        putIfEntityHas(row, "typeParameters", () -> e.getTypeParameters());
        if (debug) {
            row.put("modifiers", e.getModifiers());
            row.put("rawReturnType", e.getRawReturnType());
            row.put("rawFieldType", e.getRawFieldType());
            row.put("extData", e.getExtData());
        }
        return row;
    }

    private Map<String, Object> callRow(NopCodeCall e) {
        Map<String, Object> row = base();
        row.put("id", e.getId());
        row.put("callerId", e.getCallerId());
        row.put("calleeId", e.getCalleeId());
        row.put("fileId", e.getFileId());
        row.put("line", e.getLine());
        row.put("column", e.getColumn());
        row.put("callType", e.getCallType());
        row.put("provenance", e.getProvenance());
        putIfEntityHas(row, "confidence", () -> e.getConfidence());
        return row;
    }

    private Map<String, Object> inheritanceRow(NopCodeInheritance e, Map<String, String> symbolQnById) {
        Map<String, Object> row = base();
        row.put("id", e.getId());
        row.put("subTypeId", e.getSubTypeId());
        row.put("superTypeId", e.getSuperTypeId());
        row.put("superTypeQualifiedName", symbolQnById.get(e.getSuperTypeId()));
        row.put("relationType", e.getRelationType());
        row.put("provenance", e.getProvenance());
        return row;
    }

    private Map<String, Object> annotationRow(NopCodeAnnotationUsage e, Map<String, String> symbolQnById) {
        Map<String, Object> row = base();
        row.put("id", e.getId());
        row.put("annotationTypeId", e.getAnnotationTypeId());
        row.put("annotationTypeQualifiedName", symbolQnById.get(e.getAnnotationTypeId()));
        row.put("annotatedSymbolId", e.getAnnotatedSymbolId());
        row.put("attributes", e.getAttributes());
        row.put("line", e.getLine());
        row.put("column", e.getColumn());
        row.put("provenance", e.getProvenance());
        return row;
    }

    private Map<String, Object> usageRow(NopCodeUsage e) {
        Map<String, Object> row = base();
        row.put("id", e.getId());
        row.put("kind", e.getKind());
        row.put("symbolId", e.getSymbolId());
        row.put("fileId", e.getFileId());
        row.put("enclosingSymbolId", e.getEnclosingSymbolId());
        row.put("line", e.getLine());
        row.put("column", e.getColumn());
        row.put("provenance", e.getProvenance());
        return row;
    }

    private Map<String, Object> dependencyRow(NopCodeDependency e) {
        Map<String, Object> row = base();
        row.put("id", e.getId());
        row.put("sourceFilePath", e.getSourceFilePath());
        row.put("targetFilePath", e.getTargetFilePath());
        row.put("importStatement", e.getImportStatement());
        row.put("resolved", e.getResolved());
        return row;
    }

    private Map<String, Object> resourceDependencyRow(NopResourceDependency e) {
        Map<String, Object> row = base();
        row.put("id", e.getId());
        row.put("fromPath", e.getFromPath());
        row.put("toPath", e.getToPath());
        row.put("edgeType", e.getEdgeType());
        row.put("deltaLayer", e.getDeltaLayer());
        row.put("layerPriority", e.getLayerPriority());
        row.put("moduleId", e.getModuleId());
        row.put("resolved", e.getResolved());
        row.put("heuristic", e.getHeuristic());
        row.put("extractorId", e.getExtractorId());
        return row;
    }

    private Map<String, Object> semanticRow(NopCodeSemanticEdge e) {
        Map<String, Object> row = base();
        row.put("id", e.getId());
        row.put("sourceSymbolId", e.getSourceSymbolId());
        row.put("targetSymbolId", e.getTargetSymbolId());
        row.put("directed", e.getDirected());
        row.put("relationType", e.getRelationType());
        row.put("confidence", e.getConfidence());
        row.put("confidenceScore", e.getConfidenceScore());
        row.put("rationale", e.getRationale());
        row.put("extractorId", e.getExtractorId());
        row.put("provenance", e.getProvenance());
        return row;
    }

    private Map<String, Object> flowRow(NopCodeFlow e) {
        Map<String, Object> row = base();
        row.put("id", e.getId());
        row.put("name", e.getName());
        row.put("entryPointId", e.getEntryPointId());
        row.put("depth", e.getDepth());
        row.put("symbolCount", e.getSymbolCount());
        row.put("fileSpread", e.getFileSpread());
        row.put("externalScore", e.getExternalScore());
        row.put("securityScore", e.getSecurityScore());
        row.put("testGap", e.getTestGap());
        row.put("depthScore", e.getDepthScore());
        row.put("overallScore", e.getOverallScore());
        return row;
    }

    private Map<String, Object> dataFlowRow(NopCodeDataFlow e) {
        Map<String, Object> row = base();
        row.put("id", e.getId());
        row.put("enclosingSymbolId", e.getEnclosingSymbolId());
        row.put("varName", e.getVarName());
        row.put("defSiteKind", e.getDefSiteKind());
        row.put("defSymbolId", e.getDefSymbolId());
        row.put("defLine", e.getDefLine());
        row.put("defColumn", e.getDefColumn());
        row.put("useSymbolId", e.getUseSymbolId());
        row.put("useLine", e.getUseLine());
        row.put("useColumn", e.getUseColumn());
        row.put("flowKind", e.getFlowKind());
        row.put("provenance", e.getProvenance());
        return row;
    }

    private Map<String, Object> unresolvedRow(NopCodeUnresolvedRef e) {
        Map<String, Object> row = base();
        row.put("id", e.getId());
        row.put("fromSymbolId", e.getFromSymbolId());
        row.put("referenceName", e.getReferenceName());
        row.put("referenceKind", e.getReferenceKind());
        row.put("line", e.getLine());
        row.put("column", e.getColumn());
        row.put("candidates", parseCandidates(e.getCandidates()));
        row.put("status", e.getStatus());
        row.put("resolvedTargetId", e.getResolvedTargetId());
        return row;
    }

    private Object parseCandidates(String candidatesJson) {
        if (candidatesJson == null || candidatesJson.isEmpty())
            return Collections.emptyList();
        try {
            Object parsed = JsonTool.parse(candidatesJson);
            if (parsed instanceof List) {
                return (List<String>) parsed;
            }
            return Collections.emptyList();
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    /**
     * routes 是派生集合：symbols[kind=ROUTE].extData 持有 httpMethod/routePath/handlerSymbolId。
     */
    private List<Map<String, Object>> loadRoutes(String indexId, Map<String, String> symbolQnById) {
        IEntityDao<NopCodeSymbol> dao = daoProvider.daoFor(NopCodeSymbol.class);
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.and(
                FilterBeans.eq("indexId", indexId),
                FilterBeans.eq("kind", "ROUTE")));
        query.addOrderField("qualifiedName", false);
        List<NopCodeSymbol> rows = dao.findAllByQuery(query);
        // qn → id 表，用于 handlerQualifiedName join 派生
        Map<String, String> idByQn = new LinkedHashMap<>();
        for (NopCodeSymbol row : rows) {
            if (row.getQualifiedName() != null) {
                idByQn.put(row.getQualifiedName(), row.getId());
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (NopCodeSymbol row : rows) {
            Map<String, Object> ext = parseExt(row.getExtData());
            Map<String, Object> r = base();
            r.put("httpMethod", ext.get("httpMethod"));
            r.put("routePath", ext.get("routePath"));
            Object handlerId = ext.get("handlerSymbolId");
            r.put("handlerSymbolId", handlerId);
            r.put("handlerQualifiedName", handlerId instanceof String ? symbolQnById.get(handlerId) : null);
            out.add(r);
        }
        return out;
    }

    private Map<String, Object> parseExt(String extData) {
        if (extData == null || extData.isEmpty())
            return new LinkedHashMap<>();
        try {
            Map<String, Object> parsed = JsonTool.parseMap(extData);
            return parsed != null ? parsed : new LinkedHashMap<>();
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }


    // ===== 能力集裁剪辅助 =====

    private void putIfEntityHas(Map<String, Object> row, String name, java.util.function.Supplier<Object> getter) {
        try {
            row.put(name, getter.get());
        } catch (Exception e) {
            // 实体缺列（模型扩展未落地）：白名单裁剪，不导出恒 null 列
            LOG.debug("Export field {} skipped: entity lacks column", name);
        }
    }

    /**
     * 反射版能力裁剪：实体未生成该属性（如 notGenCode 列）时跳过，不导出恒 null 列。
     */
    private void putIfEntityHasGetter(Map<String, Object> row, Object entity, String prop) {
        try {
            String getter = "get" + Character.toUpperCase(prop.charAt(0)) + prop.substring(1);
            Object value = entity.getClass().getMethod(getter).invoke(entity);
            row.put(prop, value);
        } catch (NoSuchMethodException e) {
            LOG.debug("Export field {} skipped: entity lacks column", prop);
        } catch (Exception e) {
            LOG.debug("Export field {} skipped", prop, e);
        }
    }

    private Map<String, Object> base() {
        return new LinkedHashMap<>();
    }
}
