/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.core.resource.component;

import io.nop.api.core.annotations.core.GlobalInstance;
import io.nop.api.core.config.IConfigRefreshable;
import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.resource.IResourceReference;
import io.nop.api.core.util.Guard;
import io.nop.api.core.util.ICancellable;
import io.nop.api.core.util.IComponentModel;
import io.nop.api.core.util.IFreezable;
import io.nop.commons.cache.GlobalCacheRegistry;
import io.nop.commons.lang.impl.Cancellable;
import io.nop.commons.util.CollectionHelper;
import io.nop.commons.util.StringHelper;
import io.nop.commons.util.objects.Pair;
import io.nop.core.CoreConfigs;
import io.nop.api.core.time.CoreMetrics;
import io.nop.core.resource.IResource;
import io.nop.core.resource.IResourceObjectLoader;
import io.nop.core.resource.ResourceConstants;
import io.nop.core.resource.ResourceHelper;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.cache.IObjectChangeDetectable;
import io.nop.core.resource.cache.IResourceLoadingCache;
import io.nop.core.resource.component.version.ResourceVersionHelper;
import io.nop.core.resource.deps.DefaultResourceChangeChecker;
import io.nop.core.resource.deps.IResourceChangeChecker;
import io.nop.core.resource.deps.ResourceChangeCheckResult;
import io.nop.core.resource.deps.ResourceDependencySet;
import io.nop.core.resource.deps.ResourceDependsHelper;
import io.nop.core.resource.impl.UnknownResource;
import io.nop.core.resource.tenant.ResourceTenantManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static io.nop.core.CoreErrors.ARG_COMPONENT_PATH;
import static io.nop.core.CoreErrors.ARG_FILE_TYPE;
import static io.nop.core.CoreErrors.ARG_FROM_MODEL_TYPE;
import static io.nop.core.CoreErrors.ARG_MODEL_TYPE;
import static io.nop.core.CoreErrors.ARG_MODEL_TYPE2;
import static io.nop.core.CoreErrors.ARG_RESOURCE_PATH;
import static io.nop.core.CoreErrors.ARG_TO_MODEL_TYPE;
import static io.nop.core.CoreErrors.ARG_TRANSFORM;
import static io.nop.core.CoreErrors.ERR_COMPONENT_INVALID_MODEL_PATH;
import static io.nop.core.CoreErrors.ERR_COMPONENT_MODEL_FILE_TYPE_CONFLICT;
import static io.nop.core.CoreErrors.ERR_COMPONENT_MODEL_TRANSFORMER_ALREADY_EXISTS;
import static io.nop.core.CoreErrors.ERR_COMPONENT_NO_LOADER_FOR_PATH;
import static io.nop.core.CoreErrors.ERR_COMPONENT_NOT_COMPOSITE_COMPONENT;
import static io.nop.core.CoreErrors.ERR_COMPONENT_UNDEFINED_COMPONENT_MODEL_TRANSFORM;
import static io.nop.core.CoreErrors.ERR_COMPONENT_UNKNOWN_FILE_TYPE_FOR_MODEL_TYPE;
import static io.nop.core.CoreErrors.ERR_COMPONENT_UNKNOWN_MODEL_FILE_TYPE;
import static io.nop.core.resource.component.version.ResourceVersionHelper.isVersionFile;

@GlobalInstance
public class ResourceComponentManager implements IResourceComponentManager, IConfigRefreshable, IResourceChangeChecker {
    static final Logger LOG = LoggerFactory.getLogger(ResourceComponentManager.class);

    private static volatile IResourceComponentManager _instance = new ResourceComponentManager(true);

    public static IResourceComponentManager instance() {
        return _instance;
    }

    /**
     * 具体管理器形态（observability WI3，Plan 2636）：模型触达监听器注册面在具体类上，
     * 供 devtools 侧注册/反注册。全局实例非本类实现时显式失败（不静默）。
     */
    public static ResourceComponentManager instanceAsManager() {
        if (!(_instance instanceof ResourceComponentManager))
            throw new UnsupportedOperationException("model load listener requires ResourceComponentManager instance");
        return (ResourceComponentManager) _instance;
    }

    public static void registerInstance(IResourceComponentManager instance) {
        _instance = instance;
    }

    private IResourceDependencyManager dependsManager = ResourceTenantManager.instance().makeDependencyManager(this);

    private Map<String, ComponentModelConfig> modelTypeConfigs = new ConcurrentHashMap<>();
    private Map<String, ComponentModelLoader> fileTypeLoaders = new ConcurrentHashMap<>();
    private Map<String, List<ComponentModelConfig>> fileTypeToGenerators = new ConcurrentHashMap<>();

    private Map<Pair<String, String>, IComponentTransformer<Object, Object>> modelTypeTransformers = new ConcurrentHashMap<>();

    private Map<String, IResourceLoadingCache<ComponentCacheEntry>> modelCaches = new ConcurrentHashMap<>();

    private IResourceChangeChecker changeChecker = DefaultResourceChangeChecker.INSTANCE;

    private boolean registerCache;

    // observability WI3（Plan 2636）：模型触达监听器（touch 语义——命中与加载同视）。
    // 列表空时通知路径零开销（生产常态）；JDK-only SPI，无模块依赖。
    private final CopyOnWriteArrayList<IResourceModelLoadListener> modelLoadListeners = new CopyOnWriteArrayList<>();

    public void addModelLoadListener(IResourceModelLoadListener listener) {
        Guard.notNull(listener, "listener");
        modelLoadListeners.add(listener);
    }

    public void removeModelLoadListener(IResourceModelLoadListener listener) {
        modelLoadListeners.remove(listener);
    }

    public ResourceComponentManager(boolean registerCache) {
        this.registerCache = registerCache;
    }

    class ModelLoader implements IResourceObjectLoader<ComponentCacheEntry> {
        private final String modelType;

        public ModelLoader(String modelType) {
            this.modelType = modelType;
        }

        @Override
        public ComponentCacheEntry loadObjectFromPath(String path) {
            Pair<String, IResourceObjectLoader<Object>> pair = resolveModelLoader(path, modelType);
            if (pair == null)
                throw new NopException(ERR_COMPONENT_NO_LOADER_FOR_PATH).param(ARG_RESOURCE_PATH, path);

            Object model;
            if (!ResourceTenantManager.supportTenant(path)) {
                model = ContextProvider.runWithoutTenantId(() -> pair.getValue().loadObjectFromPath(pair.getKey()));
            } else {
                model = pair.getValue().loadObjectFromPath(pair.getKey());
            }

            if (model instanceof IFreezable) {
                IFreezable freezable = (IFreezable) model;
                if (!freezable.frozen())
                    freezable.freeze(true);
            }

            ComponentCacheEntry entry = new ComponentCacheEntry();
            entry.model = model;
            return entry;
        }
    }

    @Override
    public void refreshConfig() {
        for (IResourceLoadingCache<?> cache : this.modelCaches.values()) {
            cache.refreshConfig();
        }
    }

    @Override
    public void clearAllCache() {
        for (IResourceLoadingCache<?> cache : this.modelCaches.values()) {
            cache.clear();
        }

        // 清空资源文件的依赖关系缓存
        dependsManager.clearDependencies();
    }

    /**
     * C7-008（plan 2548）：条目失效/清理时的逐条淘汰入口（委托 dependsManager）。
     */
    public void removeDependency(String resourcePath) {
        this.dependsManager.removeDependency(resourcePath);
    }

    public void setChangeChecker(IResourceChangeChecker changeChecker) {
        this.changeChecker = Guard.notNull(changeChecker, "changeChecker");
    }

    @Override
    public void clearDependencies() {
        dependsManager.clearDependencies();
    }

    @Override
    public ResourceChangeCheckResult checkChanged(String resourcePath, long lastModified) {
        return changeChecker.checkChanged(resourcePath, lastModified);
    }

    @Override
    public boolean isDependencyChanged(String path) {
        return dependsManager.isDependencyChanged(path);
    }

    @Override
    public boolean isAnyDependsChange(Collection<ResourceDependencySet> depends) {
        return dependsManager.isAnyDependsChange(depends);
    }

    Pair<String, IResourceObjectLoader<Object>> resolveModelLoader(String path, String modelType) {
        if (path.startsWith(ResourceConstants.RESOLVE_PREFIX)) {
            int pos = path.indexOf(':');
            if (pos < 0)
                throw new NopException(ERR_COMPONENT_INVALID_MODEL_PATH)
                        .param(ARG_RESOURCE_PATH, path);
            String subName = path.substring(pos + 1);
            ComponentModelConfig config = modelTypeConfigs.get(modelType);
            String dir = config.getResolveInDir();
            String fullPath = StringHelper.appendPath(dir, subName);
            for (Map.Entry<String, ComponentModelConfig.LoaderConfig> entry : config.getLoaders().entrySet()) {
                String fileType = entry.getKey();
                IResource resource = VirtualFileSystem.instance().getResource(fullPath + "." + fileType);
                if (resource.exists())
                    return Pair.of(resource.getPath(), entry.getValue().getLoader());
                LOG.info("nop.resource.try-resolve-file-not-exists:{}", resource.getPath());
            }

            // 如果支持版本且当前传入的路径没有包含版本，则尝试查找版本号最大的数据返回
            if (config.isSupportVersion() && !ResourceVersionHelper.endsWithNumberVersion(subName)) {
                for (Map.Entry<String, ComponentModelConfig.LoaderConfig> entry : config.getLoaders().entrySet()) {
                    String fileType = entry.getKey();
                    Collection<? extends IResource> resources = VirtualFileSystem.instance().getChildren(fullPath);
                    resources = resources.stream().filter(res -> isVersionFile(res, fileType))
                            .sorted(ResourceVersionHelper::compareResourceVersion).collect(Collectors.toList());
                    if (!resources.isEmpty()) {
                        IResource resource = CollectionHelper.first(resources);
                        return Pair.of(resource.getPath(), entry.getValue().getLoader());
                    }
                }
            }

            if (config.getResolveDefaultLoader() != null) {
                return Pair.of(path, config.getResolveDefaultLoader());
            } else {
                return null;
            }
        } else {
            String fileType = StringHelper.fileType(path);
            return Pair.of(path, requireLoader(modelType, fileType));
        }
    }

    @Override
    public ICancellable registerComponentModelConfig(ComponentModelConfig config) {
        LOG.info("ResourceComponentManager.registerComponentModelConfig:modelType={}", config.getModelType());

        Cancellable cancellable = new Cancellable();
        cancellable.appendOnCancelTask(() -> {
            LOG.info("ResourceComponentManager.unregisterComponentModelConfig:modelType={}", config.getModelType());
        });

        String modelType = config.getModelType();
        Guard.notEmpty(config.getModelType(), "modelType");
        Guard.checkArgument(!modelTypeConfigs.containsKey(modelType),
                "component with the same model type already exists", modelType);
        //Guard.notEmpty(config.getLoaders(), "model type loaders:"+config.getModelType());
        modelTypeConfigs.put(modelType, config);

        cancellable.appendOnCancel(r -> modelTypeConfigs.remove(modelType, config));

        for (Map.Entry<String, ComponentModelConfig.LoaderConfig> entry : config.getLoaders()
                .entrySet()) {
            String fileType = entry.getKey();
            cancellable.appendOnCancelTask(registerComponentModelLoader(modelType, fileType, entry.getValue().getLoader(), false));
        }

        if (config.getTransformers() != null) {
            for (Map.Entry<String, IComponentTransformer<Object, Object>> entry : config.getTransformers()
                    .entrySet()) {
                cancellable.appendOnCancelTask(registerComponentModelTransformer(config.getModelType(), entry.getKey(),
                        entry.getValue(), false));
            }
        }

        return cancellable;
    }

    protected Runnable registerComponentModelLoader(String modelType, String fileType,
                                                    IResourceObjectLoader<Object> loader, boolean replace) {
        Guard.notEmpty(modelType, "modelType");
        Guard.notEmpty(fileType, "fileType");
        Guard.notNull(loader, "loader");

        ComponentModelLoader modelLoader = new ComponentModelLoader(modelType, loader);
        if (replace) {
            fileTypeLoaders.put(fileType, modelLoader);
        } else {
            ComponentModelLoader old = fileTypeLoaders.putIfAbsent(fileType, modelLoader);
            if (old != null) {
                throw new NopException(ERR_COMPONENT_MODEL_FILE_TYPE_CONFLICT).param(ARG_FILE_TYPE, fileType)
                        .param(ARG_MODEL_TYPE, old.getModelType()).param(ARG_MODEL_TYPE2, modelType);
            }
        }
        return () -> fileTypeLoaders.remove(fileType, modelLoader);
    }

    protected Runnable registerComponentModelTransformer(String fromModelType, String toModelType,
                                                         IComponentTransformer<Object, Object> transformer, boolean replace) {
        Guard.notEmpty(fromModelType, "fromModelType");
        Guard.notEmpty(toModelType, "toModelType");
        Guard.notEmpty(transformer, "transformer");

        Pair<String, String> key = Pair.of(fromModelType, toModelType);
        if (replace) {
            modelTypeTransformers.put(key, transformer);
        } else {
            IComponentTransformer<Object, Object> old = modelTypeTransformers.putIfAbsent(Pair.of(fromModelType, toModelType), transformer);
            if (old != null)
                throw new NopException(ERR_COMPONENT_MODEL_TRANSFORMER_ALREADY_EXISTS)
                        .param(ARG_FROM_MODEL_TYPE, fromModelType).param(ARG_TO_MODEL_TYPE, toModelType);
        }

        return () -> modelTypeTransformers.remove(key, transformer);
    }

    @Override
    public Map<String, ComponentModelConfig> getAllModelConfigs() {
        return modelTypeConfigs;
    }

    @Override
    public Object loadComponentModelByUrl(String modelUrl) {
        String resourcePath = modelUrl;
        String transform = null;
        String subName = null;

        int pos = resourcePath.indexOf('#');
        if (pos > 0) {
            subName = resourcePath.substring(pos + 1);
            resourcePath = resourcePath.substring(0, pos);
        }
        pos = resourcePath.indexOf('?');
        if (pos > 0) {
            // url格式为 resourcePath?paramName=paramValue，例如 /a/b.xmeta?transform=xdef&sub=MyObject
            Map<String, String> params = StringHelper.parseSimpleQuery(resourcePath.substring(pos + 1));
            resourcePath = resourcePath.substring(0, pos);
            transform = params.get(COMPONENT_URL_PARAM_TRANSFORM);
            String sub = params.get(COMPONENT_URL_PARAM_SUB);
            if (!StringHelper.isEmpty(sub))
                subName = sub;
        }

        Object model;
        if (!StringHelper.isEmpty(transform)) {
            model = loadComponentModel(resourcePath, transform);
        } else {
            model = loadComponentModel(resourcePath);
        }
        if (!StringHelper.isEmpty(subName)) {
            model = getSubComponent(resourcePath, model, subName);
        }
        return model;
    }

    IComponentModel getSubComponent(String resourcePath, Object model, String subName) {
        if (!(model instanceof ICompositeComponentModel))
            throw new NopException(ERR_COMPONENT_NOT_COMPOSITE_COMPONENT).param(ARG_COMPONENT_PATH, resourcePath);
        return ((ICompositeComponentModel) model).getSubComponent(subName);
    }

    @Override
    public Object loadComponentModel(String resourcePath, String transform) {
        long beginTime = CoreMetrics.currentTimeMillis();
        try {
            String modelType = findModelTypeFromPath(resourcePath);
            IComponentTransformer<Object, Object> transformer = getTransformer(modelType, transform);

            IResourceLoadingCache<ComponentCacheEntry> cache = makeModelCache(modelType, resourcePath);
            ComponentCacheEntry entry = cache.require(resourcePath);
            if (StringHelper.isEmpty(transform) || modelType.equals(transform)) {
                logLoadUsedTime(resourcePath, beginTime);
                return entry.model;
            }

            // 1.7-C2-003（plan 2547 裁定 A）：原实现把 transformer.transform（编译级重计算）放在
            // ConcurrentHashMap.computeIfAbsent 的 mapping function 内执行——CHM bin 锁内重活，且
            // transformer 若再入同一 map 会触发递归 compute。改为「CompletableFuture 占位 + 锁外构建」。
            // 判定「是否本次新建」必须用 boolean[]（computeIfAbsent 的返回值区分不出既有/新建，
            // 见设计 §四.1 / draft review R1 B-4）。
            final boolean[] created = new boolean[1];
            CompletableFuture<Object> future = entry.transformed.computeIfAbsent(transform, k -> {
                created[0] = true;
                return new CompletableFuture<>();
            });
            if (created[0]) {
                try {
                    Object value = transformer.transform(entry.model);
                    future.complete(value);
                } catch (Throwable e) {
                    // 1.7-C2-003（closure audit R1 M-1）：失败后**移除占位**——避免把瞬态错误
                    //（类加载器竞态、磁盘抖动）永久固化在缓存里，使后续调用永远拿到同一失败。
                    // 下次调用会重新尝试（与旧 computeIfAbsent 语义一致）。
                    entry.transformed.remove(transform, future);
                    future.completeExceptionally(e);
                }
            }
            try {
                return future.join();
            } catch (CompletionException e) {
                Throwable cause = e.getCause();
                throw NopException.adapt(cause == null ? e : cause);
            } finally {
                logLoadUsedTime(resourcePath, beginTime);
            }
        } catch (RuntimeException e) {
            // 加载失败路径同样记录耗时（WI6 观测面完整）
            logLoadUsedTime(resourcePath, beginTime);
            throw e;
        }
    }

    /**
     * observability WI6（Plan 2624）：XDSL 加载耗时观测——debug 逐次记录，超过
     * {@code nop.core.component.load-slow-threshold}（缺省 200ms）时 warn。
     * 仅覆盖正常加载路径（缓存命中/重载均计）；parseComponentModel 的 parse-only
     * 路径不在此面（Plan 2622/2624 范围裁定）。
     */
    private void logLoadUsedTime(String resourcePath, long beginTime) {
        long usedTime = CoreMetrics.currentTimeMillis() - beginTime;
        if (LOG.isDebugEnabled())
            LOG.debug("nop.core.component.load:resource={},usedTime={}", resourcePath, usedTime);
        int threshold = CoreConfigs.CFG_COMPONENT_LOAD_SLOW_THRESHOLD.get();
        if (usedTime > threshold)
            LOG.warn("nop.core.component.load-slow:resource={},usedTime={},threshold={}",
                    resourcePath, usedTime, threshold);
        if (!modelLoadListeners.isEmpty()) {
            for (IResourceModelLoadListener listener : modelLoadListeners) {
                try {
                    listener.onModelLoaded(resourcePath, usedTime);
                } catch (Throwable e) {
                    // 监听器故障不中断模型加载（隔离 + WARN 显式记录，不静默吞）
                    LOG.warn("nop.core.component.load-listener-fail:resource={}", resourcePath, e);
                }
            }
        }
    }

    private IComponentTransformer<Object, Object> getTransformer(String modelType, String transform) {

        if (!StringHelper.isEmpty(transform) && !modelType.equals(transform)) {
            IComponentTransformer<Object, Object> transformer = modelTypeTransformers
                    .get(Pair.of(modelType, transform));
            if (transformer == null)
                throw new NopException(ERR_COMPONENT_UNDEFINED_COMPONENT_MODEL_TRANSFORM)
                        .param(ARG_MODEL_TYPE, modelType).param(ARG_TRANSFORM, transform);
            return transformer;
        } else {
            return null;
        }
    }

    @Override
    public void clearCache(String modelType) {
        IResourceLoadingCache<?> cache = modelCaches.get(modelType);
        if (cache != null)
            cache.clear();
    }

    public void removeCachedModel(String path) {
        ComponentModelConfig config = getModelConfigByModelPath(path);
        IResourceLoadingCache<?> cache = getModelCache(config.getModelType());
        if (cache != null) {
            cache.remove(path);
        }
    }

    protected String findModelTypeFromPath(String resourcePath) {
        String fileType = StringHelper.fileType(resourcePath);
        ComponentModelLoader loader = findByFileType(fileTypeLoaders, fileType);
        if (loader != null)
            return loader.getModelType();

        ComponentModelConfig config = requireModelConfigByModelPath(resourcePath);
        return config.getModelType();
    }

    @Override
    public Object loadComponentModel(String resourcePath) {
        long beginTime = CoreMetrics.currentTimeMillis();
        try {
            String modelType = findModelTypeFromPath(resourcePath);
            IResourceLoadingCache<ComponentCacheEntry> cache = makeModelCache(modelType, resourcePath);
            return cache.require(resourcePath).model;
        } finally {
            logLoadUsedTime(resourcePath, beginTime);
        }
    }

    @Override
    public Object parseComponentModel(IResource resource) {
        ComponentModelConfig config = requireModelConfigByModelPath(resource.getPath());
        Pair<String, IResourceObjectLoader<Object>> pair =
                resolveModelLoader(resource.getPath(), config.getModelType());
        if (pair == null)
            throw new IllegalArgumentException("nop.err.unsupported-resource-file:" + resource.getPath());
        return pair.getRight().loadObjectFromResource(resource);
    }

    @Override
    public Object parseComponentModel(IResource resource, String transform) {
        ComponentModelConfig config = requireModelConfigByModelPath(resource.getPath());
        Pair<String, IResourceObjectLoader<Object>> pair =
                resolveModelLoader(resource.getPath(), config.getModelType());
        if (pair == null)
            throw new IllegalArgumentException("nop.err.unsupported-resource-file:" + resource.getPath());

        Object model = pair.getRight().loadObjectFromResource(resource);

        IComponentTransformer<Object, Object> transformer = getTransformer(config.getModelType(), transform);
        if (transformer == null)
            return model;
        return transformer.transform(model);
    }

    static class ComponentCacheEntry implements IObjectChangeDetectable {
        Object model;
        /** 1.7-C2-003：值类型为 CompletableFuture（占位-完成模式），见 loadComponentModel。 */
        Map<String, CompletableFuture<Object>> transformed = new ConcurrentHashMap<>();

        @Override
        public boolean isObjectChanged() {
            if (model instanceof IObjectChangeDetectable)
                return ((IObjectChangeDetectable) model).isObjectChanged();
            return false;
        }
    }

    private IResourceLoadingCache<ComponentCacheEntry> makeModelCache(String modelType, String path) {
        Map<String, IResourceLoadingCache<ComponentCacheEntry>> caches = modelCaches;

        return caches.computeIfAbsent(modelType, k -> {
            String name = "model-cache-" + modelType;
            IResourceLoadingCache<ComponentCacheEntry> cache = ResourceTenantManager.instance()
                    .makeLoadingCache(name, new ModelLoader(modelType), null);
            if (registerCache)
                GlobalCacheRegistry.instance().register(cache);
            return cache;
        });
    }

    private IResourceLoadingCache<ComponentCacheEntry> getModelCache(String modelType) {
        return modelCaches.get(modelType);
    }

//    private ComponentModelConfig requireModelConfigByModelType(String modelType) {
//        ComponentModelConfig config = modelTypeConfigs.get(modelType);
//        if (config == null)
//            throw new NopException(ERR_COMPONENT_UNKNOWN_MODEL_TYPE).param(ARG_MODEL_TYPE, modelType);
//        return config;
//    }

    @Override
    public ComponentModelConfig getModelConfigByModelPath(String path) {
        if (path.startsWith(ResourceConstants.RESOLVE_PREFIX)) {
            int pos = path.indexOf(':');
            if (pos < 0)
                throw new NopException(ERR_COMPONENT_INVALID_MODEL_PATH)
                        .param(ARG_RESOURCE_PATH, path);
            String modelType = path.substring(ResourceConstants.RESOLVE_PREFIX.length(), pos);
            return modelTypeConfigs.get(modelType);
        }

        ComponentModelLoader loader = findByFileType(fileTypeLoaders, StringHelper.fileType(path));
        return loader == null ? null : modelTypeConfigs.get(loader.getModelType());
    }

    @Override
    public ComponentModelConfig getModelConfigByFileType(String fileType) {
        ComponentModelLoader loader = findByFileType(fileTypeLoaders, fileType);
        return loader == null ? null : modelTypeConfigs.get(loader.getModelType());
    }

    @Override
    public ComponentModelLoader getComponentModelLoader(String fileType) {
        ComponentModelLoader loader = findByFileType(fileTypeLoaders, fileType);
        return loader;
    }

    private ComponentModelConfig requireModelConfigByModelPath(String path) {
        ComponentModelConfig config = getModelConfigByModelPath(path);
        if (config == null)
            throw new NopException(ERR_COMPONENT_UNKNOWN_MODEL_FILE_TYPE)
                    .param(ARG_FILE_TYPE, StringHelper.fileType(path)).param(ARG_RESOURCE_PATH, path);
        return config;
    }

    private IResourceObjectLoader<Object> requireLoader(String modelType, String fileType) {
        ComponentModelLoader loader = fileTypeLoaders.get(fileType);
        if (loader == null) {
            int pos = fileType.lastIndexOf('.');
            if (pos > 0) {
                fileType = fileType.substring(pos + 1);
                loader = fileTypeLoaders.get(fileType);
            }
        }
        if (loader == null || !loader.getModelType().equals(modelType))
            throw new NopException(ERR_COMPONENT_UNKNOWN_FILE_TYPE_FOR_MODEL_TYPE).param(ARG_FILE_TYPE, fileType)
                    .param(ARG_MODEL_TYPE, modelType);
        return loader.getLoader();
    }

    private <T> T findByFileType(Map<String, T> map, String fileType) {
        T ret = map.get(fileType);
        if (ret == null) {
            int pos = fileType.indexOf('.');
            if (pos > 0) {
                ret = map.get(fileType.substring(pos + 1));
            }
        }
        return ret;
    }

    @Override
    public <T> T loadPrecompiledObject(String resourcePath) {
        String cpFile = ResourceHelper.getCpPath(resourcePath);
        IResource resource = VirtualFileSystem.instance().getResource(cpFile);
        if (!resource.exists())
            return null;
        return (T) ResourceHelper.readObject(resource);
    }

    @Override
    public IResourceReference resolveResource(String resourcePath) {
        IResourceReference resource = changeChecker.resolveResource(resourcePath);
        if (resource == null)
            resource = new UnknownResource(resourcePath);
        return resource;
    }

    @Override
    public <T> T collectDepends(String resourcePath, Supplier<T> task) {
        return dependsManager.collectDepends(resourcePath, task);
    }

    @Override
    public <T> T collectDependsTo(ResourceDependencySet dep, Supplier<T> task) {
        return dependsManager.collectDependsTo(dep, task);
    }

    @Override
    public <T> T ignoreDepends(Supplier<T> task) {
        return dependsManager.ignoreDepends(task);
    }

    @Override
    public void traceDepends(String depResourcePath) {
        dependsManager.traceDepends(depResourcePath);
    }

    @Override
    public void traceAllDepends(Collection<ResourceDependencySet> depends) {
        dependsManager.traceAllDepends(depends);
    }

    public ResourceDependencySet getResourceDepends(String resourcePath) {
        return dependsManager.getResourceDepends(resourcePath);
    }

    public ResourceDependencySet getModelDepends(String resourcePath) {
        String modelType = findModelTypeFromPath(resourcePath);
        IResourceLoadingCache<ComponentCacheEntry> cache = makeModelCache(modelType, resourcePath);
        return cache.getResourceDependsSet(resourcePath);
    }

    @Override
    public String dumpDependsSet(ResourceDependencySet deps) {
        String info = ResourceDependsHelper.dumpDependsSet(deps);
        return info;
    }

    @Override
    public <T> T runWhenDependsChanged(String path, Supplier<T> loader) {
        return dependsManager.runWhenDependsChanged(path, loader);
    }
}
