package io.nop.code.service.impl;

import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.TreeBean;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.api.core.annotations.ioc.InjectValue;
import io.nop.api.core.annotations.txn.TransactionPropagation;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.time.CoreMetrics;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.code.core.adapter.INopModelAdapter;
import io.nop.code.core.resdep.IResourceEdgeExtractor;
import io.nop.code.core.adapter.ModelAdapterRegistry;
import io.nop.code.service.NopCodeErrors;
import io.nop.code.service.adapter.NopCodeModelSymbolStore;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.code.service.graph.ResourceGraphBuilder;
import io.nop.commons.collections.IterableIterator;
import io.nop.core.resource.IResource;
import io.nop.core.resource.IResourceLoader;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.component.ComponentModelConfig;
import io.nop.core.resource.component.IResourceComponentManager;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.core.resource.deps.ResourceDependencySet;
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
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.nop.code.service.NopCodeErrors.ARG_EDGE_COUNT;
import static io.nop.code.service.NopCodeErrors.ARG_INDEX_ID;
import static io.nop.code.service.NopCodeErrors.ARG_LIMIT;
import static io.nop.code.service.NopCodeErrors.ERR_CODE_RESOURCE_EDGE_COUNT_EXCEEDED;

/**
 * 资源依赖索引服务（roadmap WI1，设计见 nop-code/design/deep-nop-analysis-design.md §4.1）。
 *
 * 加载即分析：不写新解析器，依赖事实由模型加载器本身产出——对每个已注册模型资源，
 * 以 collectDepends 包裹 loadComponentModel，加载后读取依赖集路径聚合为
 * NopResourceDependency 边（edgeType=LOADER_REF）。加载失败记 self-edge
 * （toPath=fromPath, resolved=false），不中断全仓索引；边数超限 fail-fast 抛错，
 * 不静默截断（有意偏离既有提取器 WARN+截断惯例，见设计 §3.2）。
 */
public class ResourceDependencyIndexService implements IResourceDependencyIndexService {
    static final Logger LOG = LoggerFactory.getLogger(ResourceDependencyIndexService.class);

    static final String EDGE_TYPE_LOADER_REF = "LOADER_REF";
    static final String EDGE_TYPE_DELTA_OVERRIDE = "DELTA_OVERRIDE";
    static final String LAYER_BASE = "base";
    static final String EXTRACTOR_ID = "resource-dep-index-v1";
    static final String EXTRACTOR_ID_LOAD_FAILURE = "load-failure";
    private static final Pattern DELTA_LAYER_PATTERN = Pattern.compile("/_delta/([^/]+)/");
    private static final Pattern LAYER_ORDER_PATTERN = Pattern.compile("^L(\\d+)$");
    private static final int EDGE_SAVE_BATCH = 500;

    /** 全仓资源图超限 fail-fast（不截断），可用配置覆盖 */
    @InjectValue("@cfg:nop.code.resource-index.max-edges|1000000")
    protected int maxEdges;

    @Inject
    protected IDaoProvider daoProvider;

    @Inject
    protected IOrmTemplate ormTemplate;

    @Inject
    protected ITransactionTemplate transactionTemplate;

    // WI4：模型适配注册表（bean 注入；手工构造该服务时为 null，适配跳过并 WARN）
    protected ModelAdapterRegistry modelAdapterRegistry;

    // WI6：资源级边提取器（惰性收集，同适配器纪律）
    protected final List<IResourceEdgeExtractor> edgeExtractors = new ArrayList<>();
    private volatile boolean edgeExtractorsCollected;

    private volatile NopCodeModelSymbolStore modelSymbolStore;
    private volatile boolean adaptersCollected;

    @Inject
    public void setModelAdapterRegistry(ModelAdapterRegistry registry) {
        this.modelAdapterRegistry = registry;
    }

    /**
     * 适配器收集必须惰性：装配期访问 BeanContainer 会与容器启动竞争
     * （曾致全模块 fork 中后续 bean 未注册），首次使用时容器已就绪
     */
    private void collectEdgeExtractorsIfNeeded() {
        if (edgeExtractorsCollected)
            return;
        synchronized (this) {
            if (edgeExtractorsCollected)
                return;
            edgeExtractors.addAll(io.nop.api.core.ioc.BeanContainer.instance()
                    .getBeansOfType(IResourceEdgeExtractor.class).values());
            edgeExtractorsCollected = true;
        }
    }

    private void collectAdaptersIfNeeded() {
        if (modelAdapterRegistry == null || adaptersCollected)
            return;
        synchronized (this) {
            if (adaptersCollected)
                return;
            modelAdapterRegistry.setAdapters(io.nop.api.core.ioc.BeanContainer.instance()
                    .getBeansOfType(INopModelAdapter.class).values());
            adaptersCollected = true;
        }
    }

    private NopCodeModelSymbolStore modelSymbolStore() {
        if (modelSymbolStore == null)
            modelSymbolStore = new NopCodeModelSymbolStore(daoProvider, ormTemplate);
        return modelSymbolStore;
    }

    @Override
    public int indexResourceDependencies(String indexId, String vfsPath) {
        // 全量索引语义（plan 2635 Fix，2026-12-19）：重索引前清空该 index 旧边集——
        // 否则重复全量索引对同一唯一键累积重复行，被 WI10 全集指纹暴露为内容不稳定
        // plan 2649 Phase 2（F-nop-code-service-10）裁定：单事务原子替换——清空 + 收集 +
        // 持久化同一事务（REQUIRED；persistEdges / 模型符号 store 内层 session/事务均加入
        // 当前事务），构建中途失败（超 maxEdges / 路径非法 / 任意异常）整体回滚，旧边保留
        return transactionTemplate.runInTransaction(null, TransactionPropagation.REQUIRED, txn ->
                ormTemplate.runInSession(session -> {
                    daoProvider.daoFor(NopResourceDependency.class)
                            .deleteByQuery(new QueryBean().addFilter(FilterBeans.eq("indexId", indexId)));
                    List<IResource> resources = collectModelResources(vfsPath);
                    java.util.Set<String> paths = new java.util.LinkedHashSet<>();
                    for (IResource r : resources)
                        paths.add(r.getPath());
                    return collectAndPersist(indexId, resources, paths);
                }));
    }

    @Override
    public int rebuildEdgesForChangedPaths(String indexId, Collection<String> changedVfsPaths) {
        if (changedVfsPaths == null || changedVfsPaths.isEmpty())
            return 0;

        // 查询+删除须在同一 session/事务内（batchDeleteEntities 要求实体属于当前 session）
        List<String> reverseFromPaths = transactionTemplate.runInTransaction(null, TransactionPropagation.REQUIRED, txn ->
                ormTemplate.runInSession(session -> {
                    IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
                    // 变更路径作为 fromPath 的资源直接重收集；作为 toPath 命中的旧边，
                    // 其 fromPath 资源也须重收集（反向依赖修复：A→R 的边住在 A 的行上，只删不重建会静默丢边）
                    QueryBean touching = new QueryBean();
                    touching.addFilter(FilterBeans.eq("indexId", indexId));
                    List<TreeBean> orFilters = new ArrayList<>();
                    for (String path : changedVfsPaths) {
                        orFilters.add(FilterBeans.eq("fromPath", path));
                        orFilters.add(FilterBeans.eq("toPath", path));
                        // WI5：slot fragment 边（toPath=path#prop）随目标变更失效
                        orFilters.add(FilterBeans.like("toPath", path + "#"));
                    }
                    touching.addFilter(FilterBeans.or(orFilters));

                    List<NopResourceDependency> stale = dao.findAllByQuery(touching);
                    List<String> reverse = new ArrayList<>();
                    for (NopResourceDependency edge : stale) {
                        String from = edge.getFromPath();
                        if (!changedVfsPaths.contains(from))
                            reverse.add(from);
                    }
                    if (!stale.isEmpty())
                        dao.batchDeleteEntities(stale);
                    // WI18/plan 2640 Fix（2026-12-20）：反向依赖资源重收集为**整文件替换**语义——
                    // 重收集会重发该资源全部边，若不预删其未命中 touching 过滤的旧行（如
                    // fromPath=自身的 FLOW 边），将产生同唯一键重复行（diag: 31→32 复现）
                    if (!reverse.isEmpty()) {
                        QueryBean reverseDel = new QueryBean();
                        reverseDel.addFilter(FilterBeans.eq("indexId", indexId));
                        reverseDel.addFilter(FilterBeans.in("fromPath", reverse));
                        dao.deleteByQuery(reverseDel);
                    }
                    return reverse;
                }));

        Set<String> toRecollect = new LinkedHashSet<>(changedVfsPaths);
        toRecollect.addAll(reverseFromPaths);

        IResourceLoader vfs = VirtualFileSystem.instance();
        List<IResource> resources = new ArrayList<>(toRecollect.size());
        for (String path : toRecollect) {
            IResource res = vfs.getResource(path);
            if (res != null && res.exists())
                resources.add(res);
        }
        // 解析上下文（plan 2635 Fix，2026-12-19）：orm-ref 等提取器按 collectedPaths
        // 成员解析目标路径——只传变更子集会把本可解析的边重收集成 resolved=false，
        // 全集指纹随之漂移（TestGraphFingerprint (b) 复现）。故传入全 index 的
        // distinct fromPath 作为解析上下文，重收集仍只做变更子集。
        Set<String> resolutionPaths = new LinkedHashSet<>(toRecollect);
        QueryBean allPathsQuery = new QueryBean();
        allPathsQuery.addFilter(FilterBeans.eq("indexId", indexId));
        allPathsQuery.addField(io.nop.api.core.beans.query.QueryFieldBean.forField("fromPath"));
        allPathsQuery.setDistinct(true);
        for (NopResourceDependency row : daoProvider.daoFor(NopResourceDependency.class).findAllByQuery(allPathsQuery))
            resolutionPaths.add(row.getFromPath());
        return collectAndPersist(indexId, resources, resolutionPaths);
    }

    // ---- internal ----

    private List<IResource> collectModelResources(String vfsPath) {
        Set<String> suffixes = collectRegisteredSuffixes();
        if (modelAdapterRegistry != null) {
            collectAdaptersIfNeeded();
            suffixes.addAll(modelAdapterRegistry.getAllSupportedFileTypes());
        }
        if (suffixes.isEmpty()) {
            LOG.warn("nop.warn.code.resource-index.no-model-configs:vfsPath={}", vfsPath);
            return new ArrayList<>();
        }

        IResourceLoader vfs = VirtualFileSystem.instance();
        List<IResource> result = new ArrayList<>();
        // 物理路径须归一为 file: 协议（与 CodeIndexService.resolveVfsPath 同一语义），
        // 否则落入根存储导致枚举为空
        String root = normalizeVfsPath(vfsPath);
        // depthIterator 的 filter 需放行目录以便下钻（与 CodeIndexService.collectResourcesFromVfs 约定一致）
        IterableIterator<IResource> it = vfs.depthIterator(root, false, resource -> {
            if (resource.isDirectory())
                return true;
            String name = resource.getName();
            for (String suffix : suffixes) {
                if (name.endsWith(suffix))
                    return true;
            }
            return false;
        });
        while (it.hasNext()) {
            IResource res = it.next();
            if (!res.isDirectory())
                result.add(res);
        }

        if (result.isEmpty() && root.startsWith("file:")) {
            // dev VFS 可能未挂载 "/" 存储（getResource 可解析但 depthIterator 不可枚举），
            // 此时对存在的本地目录显式回退到 NIO 列目录（WARN 标记，非静默）
            java.io.File dir = new java.io.File(root.substring("file:".length()));
            if (dir.isDirectory()) {
                LOG.warn("nop.warn.code.resource-index.vfs-enumeration-fallback:root={}", root);
                try (java.util.stream.Stream<java.nio.file.Path> stream = java.nio.file.Files.walk(dir.toPath())) {
                    stream.filter(java.nio.file.Files::isRegularFile).forEach(p -> {
                        String name = p.getFileName().toString();
                        for (String suffix : suffixes) {
                            if (name.endsWith(suffix)) {
                                IResource res = vfs.getResource("file:" + p.toString().replace('\\', '/'));
                                if (res != null && res.exists())
                                    result.add(res);
                                break;
                            }
                        }
                    });
                } catch (java.io.IOException e) {
                    throw new NopException(NopCodeErrors.ERR_CODE_INVALID_PATH)
                            .param(NopCodeErrors.ARG_PATH, root)
                            .param("walkError", String.valueOf(e.getMessage()));
                }
            }
        }
        return result;
    }

    /**
     * 物理目录/绝对路径归一为 file: 协议路径（镜像 CodeIndexService.resolveVfsPath 语义）
     */
    public static String normalizeVfsPath(String path) {
        if (path == null || path.isEmpty())
            return path;
        if (path.startsWith("file:"))
            return path;
        if (path.startsWith("/"))
            return "file:" + path;
        String absPath = new java.io.File(path).getAbsolutePath().replace('\\', '/');
        return "file:" + absPath;
    }

    private INopModelAdapter findAdapter(String path) {
        if (modelAdapterRegistry == null)
            return null;
        collectAdaptersIfNeeded();
        String name = path;
        int slash = name.lastIndexOf('/');
        if (slash >= 0)
            name = name.substring(slash + 1);
        for (String fileType : modelAdapterRegistry.getAllSupportedFileTypes()) {
            if (name.endsWith(fileType))
                return modelAdapterRegistry.getAdapter(fileType);
        }
        return null;
    }

    /**
     * suffix 过滤源：ResourceComponentManager 注册的全部模型 fileType（loader key）
     */
    public static Set<String> collectRegisteredSuffixes() {
        Set<String> suffixes = new LinkedHashSet<>();
        for (ComponentModelConfig config : ResourceComponentManager.instance().getAllModelConfigs().values()) {
            if (config.getLoaders() != null)
                suffixes.addAll(config.getLoaders().keySet());
        }
        return suffixes;
    }

    private int collectAndPersist(String indexId, List<IResource> resources, java.util.Collection<String> collectedPaths) {
        IResourceComponentManager cm = ResourceComponentManager.instance();

        // 先收集全部 delta 层名，保证 layerPriority 映射确定（plan 2610 决策 4）。
        // plan 2649 Phase 2（F-nop-code-service-11）裁定：层全集来自 DB 该 index 已落库
        // deltaLayer 的 distinct 全集 ∪ 本次子集——全量路径表刚清空（同事务内删除可见），
        // 增量路径的未触碰行仍持有全量层全集，全量/增量行间 layerPriority 一致
        Set<String> layerNames = new TreeSet<>();
        for (IResource res : resources) {
            String layer = extractDeltaLayer(res.getPath());
            if (layer != null)
                layerNames.add(layer);
        }
        QueryBean layerQuery = new QueryBean();
        layerQuery.addFilter(FilterBeans.eq("indexId", indexId));
        layerQuery.addField(io.nop.api.core.beans.query.QueryFieldBean.forField("deltaLayer"));
        layerQuery.setDistinct(true);
        for (NopResourceDependency row : daoProvider.daoFor(NopResourceDependency.class).findAllByQuery(layerQuery)) {
            String layer = row.getDeltaLayer();
            if (layer != null && !LAYER_BASE.equals(layer))
                layerNames.add(layer);
        }
        Map<String, Integer> layerPriorities = buildLayerPriorities(layerNames);

        List<NopResourceDependency> edges = new ArrayList<>();
        Set<String> edgeKeys = new LinkedHashSet<>();

        for (IResource res : resources) {
            String path = res.getPath();
            int priority = layerPriorityOf(path, layerPriorities);

            // WI6：资源级语义边提取（biz-ref/flow/include；失败 WARN 隔离）
            {
                collectEdgeExtractorsIfNeeded();
                for (IResourceEdgeExtractor extractor : edgeExtractors) {
                    boolean match = false;
                    for (String ft : extractor.getSupportedFileTypes()) {
                        if (path.endsWith(ft)) {
                            match = true;
                            break;
                        }
                    }
                    if (!match)
                        continue;
                    try {
                        java.util.Set<String> pathSet = collectedPaths != null
                                ? (collectedPaths instanceof java.util.Set
                                        ? (java.util.Set<String>) collectedPaths
                                        : new java.util.HashSet<>(collectedPaths))
                                : java.util.Collections.emptySet();
                        List<io.nop.code.core.resdep.ResourceEdgeFact> facts =
                                extractor.extract(res, null, pathSet);
                        for (io.nop.code.core.resdep.ResourceEdgeFact fact : facts) {
                            String toPath = fact.getToPath();
                            String extractorId = fact.getExtractorId();
                            // WI5 信封模式：不可解析的 toPath 非路径（bizObjName/flow 名），保留原值
                            // WI18/plan 2640：heuristic 仅从提取器 fact 透传（近似边显式标记）
                            addEdge(indexId, edges, edgeKeys, fact.getEdgeType(), path, toPath,
                                    extractorId, fact.isResolved(), priority, fact.isHeuristic());
                        }
                    } catch (Exception e) {
                        LOG.warn("nop.warn.code.resource-index.edge-extract-failed:path={}", path, e);
                    }
                }
            }


            // WI4：未注册为组件模型但被适配器声明的类型（如 xbiz）→ 跳过组件加载，
            // 直接走适配器自加载分支（不产 load-failure 边）
            INopModelAdapter adapter = findAdapter(path);
            boolean componentRegistered = cm.getModelConfigByModelPath(path) != null;
            Object model = null;
            if (componentRegistered) {
                try {
                    // 模型缓存自身在加载时已将依赖记录到缓存条目依赖集（ResourceCacheEntry 经
                    // collectDependsTo 包裹加载，见 ResourceComponentManager ModelLoader 链路）；
                    // 外层再包裹 collectDependsTo 拿不到内层集（不向外传播），必须经 getModelDepends 读取
                    model = cm.loadComponentModel(path);
                } catch (Exception e) {
                    // 加载失败：self-edge 承载未解析事实，不中断全仓索引（plan 2610 决策 3/6）
                    LOG.warn("nop.warn.code.resource-index.load-failed:path={}", path, e);
                    addEdge(indexId, edges, edgeKeys, EDGE_TYPE_LOADER_REF, path, path, EXTRACTOR_ID_LOAD_FAILURE, false, priority);
                    continue;
                }
            }

            // WI4：模型符号适配（分立面故障隔离——失败 WARN + 继续，不影响边索引）
            if (adapter != null) {
                try {
                    List<io.nop.code.core.model.CodeSymbol> symbols = adapter.adaptSymbols(res, model);
                    if (!symbols.isEmpty())
                        modelSymbolStore().persist(indexId, res, symbols);
                } catch (Exception e) {
                    LOG.warn("nop.warn.code.resource-index.adapt-failed:path={}", path, e);
                }
            }

            // WI5：xbiz 的 orm-ref 血缘边（schema 确定性事实 + 诚实信封；异常 WARN 隔离）
            if (adapter instanceof io.nop.code.service.adapter.XBizModelAdapter && collectedPaths != null) {
                try {
                    List<io.nop.code.service.adapter.OrmRefEdgeExtractor.OrmRefEdge> refEdges =
                            new io.nop.code.service.adapter.OrmRefEdgeExtractor().extract(res, collectedPaths);
                    for (io.nop.code.service.adapter.OrmRefEdgeExtractor.OrmRefEdge ref : refEdges) {
                        addEdge(indexId, edges, edgeKeys, io.nop.code.service.adapter.OrmRefEdgeExtractor.EDGE_TYPE_ORM_REF,
                                path, ref.toPath, ref.extractorId, ref.resolved, priority);
                    }
                } catch (Exception e) {
                    LOG.warn("nop.warn.code.resource-index.orm-ref-failed:path={}", path, e);
                }
            }

            if (!componentRegistered) {
                // 适配器自加载类型无依赖集：不产 LOADER_REF 边（WI2 的 DELTA_OVERRIDE 分支仍适用）
                if (extractDeltaLayer(path) == null)
                    continue;
            } else {
                ResourceDependencySet deps = cm.getModelDepends(path);
                if (deps == null) {
                    // 加载成功但无缓存条目依赖集（无依赖资源）：不产边
                    if (extractDeltaLayer(path) == null)
                        continue;
                } else {
                    for (String dependPath : deps.getDependPaths()) {
                        if (dependPath.equals(path))
                            continue;
                        addEdge(indexId, edges, edgeKeys, EDGE_TYPE_LOADER_REF, path, dependPath, EXTRACTOR_ID, true, priority);
                    }
                }
            }

            // WI2：delta 资源追加 DELTA_OVERRIDE 覆盖边（delta → base，每层一条）
            String layer = extractDeltaLayer(path);
            if (layer != null) {
                String basePath = reconstructBasePath(path, layer);
                boolean baseExists = basePath != null
                        && VirtualFileSystem.instance().getResource(basePath).exists();
                addEdge(indexId, edges, edgeKeys, EDGE_TYPE_DELTA_OVERRIDE, path, basePath,
                        EXTRACTOR_ID, baseExists, priority);
            }
        }

        persistEdges(indexId, edges);

        // WI10/plan 2619 修正（plan 2635 Fix，2026-12-19）：指纹必须覆盖全图边集而非本次增量子集——
        // 增量重收集时按子集哈希回写会以部分哈希覆盖全图指纹（TestGraphFingerprint (b) 场景下
        // 子集无 resolved 边时更是直接把指纹清成 null）。persistEdges 提交后按 DB 全量 resolved 边重算。
        // WI16/plan 2641：公式与回写收敛为 ResourceGraphBuilder 单一实现（外部 store 导入器共用同一入口）。
        ResourceGraphBuilder.refreshIndexFingerprint(daoProvider, ormTemplate, indexId);
        return edges.size();
    }

    private int layerPriorityOf(String path, Map<String, Integer> layerPriorities) {
        String layer = extractDeltaLayer(path);
        if (layer == null)
            return layerPriorities.get(LAYER_BASE);
        Integer p = layerPriorities.get(layer);
        return p != null ? p : layerPriorities.get(LAYER_BASE);
    }

    /**
     * base 路径还原：去除 `/_delta/{layer}/` 段（indexOf/substring，不用正则替换——防层名元字符，
     * 保留尾斜杠语义）。layer 名取自 extractDeltaLayer 的捕获组，二者一致
     */
    public static String reconstructBasePath(String path, String layer) {
        String segment = "/_delta/" + layer + "/";
        int i = path.indexOf(segment);
        if (i < 0)
            return null;
        return path.substring(0, i) + "/" + path.substring(i + segment.length());
    }

    public static String extractDeltaLayer(String path) {
        Matcher m = DELTA_LAYER_PATTERN.matcher(path);
        if (m.find())
            return m.group(1);
        return null;
    }

    /**
     * 层序映射：L\\d+ 层按数字升序，其余按名字典序在前，Base = 最大层序 + 1（plan 2610 决策 4）
     */
    public static Map<String, Integer> buildLayerPriorities(Set<String> layerNames) {
        Map<String, Integer> result = new LinkedHashMap<>();
        List<String> sorted = new ArrayList<>(layerNames);
        sorted.sort(Comparator.comparingInt(ResourceDependencyIndexService::layerOrderKey)
                .thenComparing(Comparator.naturalOrder()));
        int i = 1;
        for (String layer : sorted) {
            result.put(layer, i++);
        }
        result.put(LAYER_BASE, i);
        return result;
    }

    private static int layerOrderKey(String layer) {
        Matcher m = LAYER_ORDER_PATTERN.matcher(layer);
        if (m.matches())
            return Integer.parseInt(m.group(1));
        return Integer.MAX_VALUE;
    }

    private void addEdge(String indexId, List<NopResourceDependency> edges, Set<String> edgeKeys,
                         String edgeType, String fromPath, String toPath, String extractorId,
                         boolean resolved, int layerPriority) {
        addEdge(indexId, edges, edgeKeys, edgeType, fromPath, toPath, extractorId,
                resolved, layerPriority, false);
    }

    /**
     * heuristic 仅由提取器 fact 透传（WI18/plan 2640 审查：其余 4 个调用点——load-failure
     * self-edge / orm-ref / LOADER_REF / DELTA_OVERRIDE——必须保持 false，非提取器事实无近似语义）
     */
    private void addEdge(String indexId, List<NopResourceDependency> edges, Set<String> edgeKeys,
                         String edgeType, String fromPath, String toPath, String extractorId,
                         boolean resolved, int layerPriority, boolean heuristic) {
        String deltaLayer = extractDeltaLayer(fromPath);
        if (deltaLayer == null)
            deltaLayer = LAYER_BASE;
        String key = String.join("\u0001", indexId, fromPath, toPath, edgeType, deltaLayer);
        if (!edgeKeys.add(key))
            return;

        if (edges.size() >= maxEdges) {
            throw new NopException(ERR_CODE_RESOURCE_EDGE_COUNT_EXCEEDED)
                    .param(ARG_INDEX_ID, indexId)
                    .param(ARG_EDGE_COUNT, edges.size())
                    .param(ARG_LIMIT, maxEdges);
        }

        NopResourceDependency edge = (NopResourceDependency) ormTemplate.newEntity(NopResourceDependency.class.getName());
        edge.setIndexId(indexId);
        edge.setFromPath(fromPath);
        edge.setToPath(toPath);
        edge.setEdgeType(edgeType);
        edge.setDeltaLayer(deltaLayer);
        edge.setLayerPriority(layerPriority);
        edge.setModuleId(resolveModuleId(fromPath));
        edge.setResolved(resolved);
        edge.setHeuristic(heuristic);
        edge.setExtractorId(extractorId);
        edge.setVersion(1);
        // 不启用租户：对齐 nop-code 全模块实体惯例（裁定见 deep-nop-analysis-design.md §3.2）
        Timestamp now = new Timestamp(CoreMetrics.currentTimeMillis());
        edge.setCreateTime(now);
        edge.setUpdateTime(now);
        edges.add(edge);
    }

    /**
     * moduleId：路径首个段（确定性规则；根路径本身或单段路径为 null）。
     * file: URI（文件系统根索引）先剥离 scheme，否则其分区全部塌缩进 `(root)`
     * （WI12/plan 2635：分区键对两类索引根都成立）。
     */
    public static String resolveModuleId(String path) {
        if (path == null || path.isEmpty())
            return null;
        if (path.startsWith("file:"))
            path = path.substring("file:".length());
        if (!path.startsWith("/"))
            return null;
        int end = path.indexOf('/', 1);
        if (end < 0)
            return null;
        return path.substring(1, end);
    }

    private void persistEdges(String indexId, List<NopResourceDependency> edges) {
        transactionTemplate.runInTransaction(null, TransactionPropagation.REQUIRED, txn ->
                ormTemplate.runInSession(session -> {
                    IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
                    int saved = 0;
                    for (NopResourceDependency edge : edges) {
                        dao.saveEntity(edge);
                        saved++;
                        if (saved % EDGE_SAVE_BATCH == 0) {
                            session.flush();
                            session.evictAll(NopResourceDependency.class.getName());
                        }
                    }
                    session.flush();
                    return saved;
                }));
    }
}
