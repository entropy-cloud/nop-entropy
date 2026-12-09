/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.biz.impl;

import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.beans.ErrorBean;
import io.nop.api.core.beans.FieldSelectionBean;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.ICancellable;
import io.nop.biz.api.IBizObject;
import io.nop.biz.api.IBizObjectManager;
import io.nop.biz.api.ITenantBizModelProvider;
import io.nop.biz.decorator.IActionDecoratorCollector;
import io.nop.biz.makerchecker.IMakerCheckerProvider;
import io.nop.biz.model.BizModel;
import io.nop.commons.cache.GlobalCacheRegistry;
import io.nop.commons.collections.SafeOrderedComparator;
import io.nop.commons.lang.impl.Cancellable;
import io.nop.commons.util.CollectionHelper;
import io.nop.core.context.IServiceContext;
import io.nop.core.exceptions.ErrorMessageManager;
import io.nop.core.resource.IResource;
import io.nop.core.resource.ResourceHelper;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.cache.IResourceLoadingCache;
import io.nop.core.resource.tenant.ResourceTenantManager;
import io.nop.graphql.core.GraphQLConstants;
import io.nop.graphql.core.ast.*;
import io.nop.graphql.core.ast._gen._GraphQLTypeDefinition;
import io.nop.graphql.core.biz.IGraphQLBizInitializer;
import io.nop.graphql.core.biz.IGraphQLSchemaInitializer;
import io.nop.graphql.core.reflection.GraphQLBizModels;
import io.nop.graphql.core.schema.IGraphQLSchemaLoader;
import io.nop.graphql.core.schema.TypeRegistry;
import io.nop.graphql.core.utils.GraphQLNameHelper;
import io.nop.xlang.xmeta.IObjMeta;
import jakarta.annotation.Nullable;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;

import java.util.*;
import java.util.stream.Collectors;

import static io.nop.graphql.core.GraphQLConfigs.CFG_GRAPHQL_DUMP_SCHEMA_ENABLED;
import static io.nop.graphql.core.GraphQLConfigs.CFG_GRAPHQL_EAGER_INIT_BIZ_OBJECT;
import static io.nop.graphql.core.GraphQLConstants.*;
import static io.nop.graphql.core.GraphQLErrors.*;

public class BizObjectManager implements IBizObjectManager, IGraphQLSchemaLoader {
    private List<Object> bizModelBeans;

    private TypeRegistry typeRegistry;

    private ICancellable cancellable;

    private GraphQLBizModels bizModels;
    private GraphQLBizModels dynBizModels;

    private List<IActionDecoratorCollector> actionDecoratorCollectors;

    private List<IGraphQLSchemaInitializer> schemaInitializers;
    private List<IGraphQLBizInitializer> bizInitializers;

    private IMakerCheckerProvider makerCheckerProvider;

    private ITenantBizModelProvider tenantBizModelProvider;
    private final IResourceLoadingCache<IBizObject> bizObjCache = ResourceTenantManager.instance().makeLoadingCache("biz-object-cache",
            this::buildBizObject, null);

    private boolean autoRegisterGlobalCache = true;

    public void setAutoRegisterGlobalCache(boolean autoRegisterGlobalCache) {
        this.autoRegisterGlobalCache = autoRegisterGlobalCache;
    }

    public void setBizModelBeans(List<Object> bizModelBeans) {
        this.bizModelBeans = bizModelBeans;
    }

    @Override
    public void setDynamicBizModels(GraphQLBizModels dynBizModels) {
        this.dynBizModels = dynBizModels;
    }

    @Inject
    public void setTenantBizModelProvider(@Nullable ITenantBizModelProvider tenantBizModelProvider) {
        this.tenantBizModelProvider = tenantBizModelProvider;
    }

    public void setBizInitializers(List<IGraphQLBizInitializer> bizInitializers) {
        if (bizInitializers != null) {
            bizInitializers.sort(SafeOrderedComparator.DEFAULT);
        }
        this.bizInitializers = bizInitializers;
    }

    public void setSchemaInitializers(List<IGraphQLSchemaInitializer> schemaInitializers) {
        this.schemaInitializers = schemaInitializers;
    }

    public void setActionDecoratorCollectors(List<IActionDecoratorCollector> actionDecoratorCollectors) {
        this.actionDecoratorCollectors = actionDecoratorCollectors;
    }

    public void setTypeRegistry(TypeRegistry typeRegistry) {
        this.typeRegistry = typeRegistry;
    }

    @Inject
    public void setMakerCheckerProvider(@Nullable IMakerCheckerProvider makerCheckerProvider) {
        this.makerCheckerProvider = makerCheckerProvider;
    }

    @PostConstruct
    public void init() {
        if (typeRegistry == null)
            typeRegistry = new TypeRegistry();

        cancellable = new Cancellable();

        if (autoRegisterGlobalCache) {
            // 幂等注册：同一实例重复 init（如容器重入/测试复用）时，全局缓存里已是
            // 本实例的 cache，直接跳过即可；同名但不同实例仍由 registry fail-fast 暴露冲突。
            if (GlobalCacheRegistry.instance().getCache(bizObjCache.getName()) != bizObjCache) {
                GlobalCacheRegistry.instance().register(bizObjCache);
                cancellable.appendOnCancelTask(() -> {
                    GlobalCacheRegistry.instance().unregister(bizObjCache);
                });
            }
        }

        if (schemaInitializers != null) {
            for (IGraphQLSchemaInitializer initializer : schemaInitializers) {
                initializer.initialize(typeRegistry);
            }
        }

        bizModels = new GraphQLBizModels();
        bizModels.build(typeRegistry, bizModelBeans);
    }

    public void delayInit() {
        if (CFG_GRAPHQL_EAGER_INIT_BIZ_OBJECT.get()) {
            for (String bizObjName : getBizObjNames()) {
                getBizObject(bizObjName);
            }
        }
        dumpGraphQLSchema();
    }

    void dumpGraphQLSchema() {
        if (!CFG_GRAPHQL_DUMP_SCHEMA_ENABLED.get())
            return;

        GraphQLDocument doc = getGraphQLDocument();
        String text = doc.toSource();
        String dumpPath = ResourceHelper.getDumpPath("/nop/main/graphql/schema.graphql");
        IResource resource = VirtualFileSystem.instance().getResource(dumpPath);
        ResourceHelper.writeText(resource, text);
    }

    public void clearCache() {
        bizObjCache.clear();
    }

    public void removeCache(String bizObjName) {
        bizObjCache.remove(bizObjName);
    }

    @PreDestroy
    public void destroy() {
        if (cancellable != null)
            cancellable.cancel();
        if (typeRegistry != null)
            typeRegistry.clear();
        bizObjCache.clear();
    }

    protected BizObjectImpl newBizObject(String bizObjName, BizModel bizModel, IObjMeta objMeta) {
        BizObjectImpl bo = new BizObjectImpl(bizObjName);
        bo.setBizModel(bizModel);
        bo.setObjMeta(objMeta);
        if (bizModel != null) {
            bo.setLocation(bizModel.getLocation());
        } else if (objMeta != null) {
            bo.setLocation(objMeta.getLocation());
        }
        return bo;
    }

    protected IBizObject buildBizObject(String bizObjName) {
        try {
            return new BizObjectBuilder(this, bizModels, dynBizModels,
                    tenantBizModelProvider, typeRegistry,
                    actionDecoratorCollectors, bizInitializers, makerCheckerProvider, this::newBizObject)
                    .buildBizObject(bizObjName);
        } catch (NopException e) {
            e.addXplStack("buildBizObject:" + bizObjName);
            throw e;
        }
    }

    @Override
    public IBizObject getBizObject(String bizObjName) throws NopException {
        return bizObjCache.get(bizObjName);
    }


    @Override
    public ApiResponse<?> buildResponse(String locale, Object result, IServiceContext rt) {
        if (result instanceof ApiResponse)
            return (ApiResponse<?>) result;

        ApiResponse<?> response;

        if (rt.getError() != null) {
            response = ErrorMessageManager.instance().buildResponseForException(locale, rt.getError());
        } else if (rt.getErrorBeans() != null && !rt.getErrorBeans().isEmpty()) {
            Collections.sort(rt.getErrorBeans(), Comparator.comparing(ErrorBean::getSeverity));
            response = ErrorMessageManager.instance().buildResponseForErrorBean(locale, rt.getErrorBeans().get(0));
        } else {
            response = ApiResponse.success(result);
        }
        response.setHeaders(rt.getResponseHeaders());

        return response;
    }

    @Override
    public GraphQLFieldDefinition getOperationDefinition(GraphQLOperationType opType, String name) {
        String bizObjName;
        String bizAction = name;
        int pos = name.lastIndexOf(OBJ_ACTION_SEPARATOR);
        if (pos < 0) {
            bizObjName = GraphQLConstants.BIZ_OBJ_NAME_ROOT;
        } else {
            bizObjName = name.substring(0, pos);
            bizAction = name.substring(pos + OBJ_ACTION_SEPARATOR.length());
        }

        IBizObject bizObj = getBizObject(bizObjName);
        if (bizObj == null)
            throw new NopException(ERR_GRAPHQL_UNDEFINED_OBJECT).param(ARG_OBJ_NAME, bizObjName);

        return bizObj.getOperationDefinition(opType, bizAction);
    }

    @Override
    public GraphQLObjectDefinition getObjectTypeDefinition(String objName) {
        return (GraphQLObjectDefinition) getTypeDefinition(objName);
    }

    @Override
    public FieldSelectionBean getFragmentDefinition(String objName, String fragmentName) {
        if (!fragmentName.startsWith(GraphQLConstants.FRAGMENT_SELECTION_PREFIX))
            throw new NopException(ERR_GRAPHQL_INVALID_FRAGMENT_SELECTION_NAME)
                    .param(ARG_BIZ_OBJ_NAME, objName)
                    .param(ARG_FRAGMENT_NAME, fragmentName);

        GraphQLObjectDefinition objType = getObjectTypeDefinition(objName);
        FieldSelectionBean selection = objType.getSelection(fragmentName);
        return selection;
    }

    @Override
    public GraphQLTypeDefinition getTypeDefinition(String objName) {
        if (GraphQLNameHelper.isGeneratedTypeName(objName) || objName.startsWith(PAGE_BEAN_PREFIX)
                || objName.startsWith(GRAPHQL_CONNECTION_PREFIX))
            return typeRegistry.getType(objName);

        GraphQLTypeDefinition def = typeRegistry.getType(objName);
        if (def != null)
            return def;

        if (objName.startsWith("i_") || objName.startsWith("g_") || objName.startsWith("e_"))
            throw new NopException(ERR_GRAPHQL_UNKNOWN_BUILTIN_TYPE).param(ARG_TYPE_NAME, objName);

        IBizObject bizObj = getBizObject(objName);
        if (bizObj == null)
            return null;
        return bizObj.getObjectDefinition();
    }

    @Override
    public GraphQLTypeDefinition resolveTypeDefinition(GraphQLType type) {
        GraphQLType baseType = type.getNullableType();
        if (!(baseType instanceof GraphQLNamedType)) {
            throw new NopException(ERR_GRAPHQL_NOT_OBJ_TYPE).param(ARG_TYPE, type);
        }

        GraphQLNamedType namedType = (GraphQLNamedType) baseType;
        if (namedType.getResolvedType() != null) {
            GraphQLDefinition def = namedType.getResolvedType();
            if (!(def instanceof GraphQLTypeDefinition))
                throw new NopException(ERR_GRAPHQL_NOT_OBJ_TYPE).param(ARG_TYPE, type);

            return (GraphQLTypeDefinition) def;
        }

        GraphQLTypeDefinition objDef = getTypeDefinition(namedType.getName());
        if (objDef == null)
            throw new NopException(ERR_GRAPHQL_UNKNOWN_OBJ_TYPE).param(ARG_TYPE_NAME, namedType.getName());
        return objDef;
    }

    @Override
    public Set<String> getBizObjNames() {
        Set<String> ret = bizModels.getBizObjNames();
        if (tenantBizModelProvider != null) {
            ret = new HashSet<>(ret);
            ret.addAll(tenantBizModelProvider.getTenantBizObjNames());
        }
        if (dynBizModels != null) {
            ret = new HashSet<>(ret);
            ret.addAll(dynBizModels.getBizObjNames());
        }
        return ret;
    }

    @Override
    public boolean containsBizObject(String bizObjName) {
        if (bizModels.containsBizObject(bizObjName))
            return true;
        if (tenantBizModelProvider != null) {
            if (tenantBizModelProvider.containsBizObject(bizObjName))
                return true;
        }
        if (dynBizModels != null && dynBizModels.containsBizObject(bizObjName)) {
            return true;
        }
        return false;
    }

    @Override
    public List<GraphQLFieldDefinition> getOperationDefinitions(GraphQLOperationType opType) {
        Set<String> bizObjNames = getBizObjNames();
        List<GraphQLFieldDefinition> defs = new ArrayList<>();
        for (String bizObjName : bizObjNames) {
            IBizObject bizObj = getBizObject(bizObjName);
            Collection<GraphQLFieldDefinition> ops = bizObj.getOperationDefinitions(opType);
            defs.addAll(ops);
        }
        return defs;
    }

    @Override
    public Map<String, GraphQLFieldDefinition> getBizOperationDefinitions(String bizObjName) {
        IBizObject bizObj = getBizObject(bizObjName);
        return bizObj.getOperationDefinitions();
    }

    @Override
    public Collection<GraphQLTypeDefinition> getTypeDefinitions() {
        Map<String, GraphQLTypeDefinition> types = new TreeMap<>();
        for (String bizObjName : getBizObjNames()) {
            IBizObject bizObj = getBizObject(bizObjName);
            if (bizObj.getObjectDefinition() != null) {
                types.put(bizObjName, bizObj.getObjectDefinition());
            }
        }
        // 加载BizObject的时候有可能会注册新的类型，因此最后再从typeRegistry获取
        CollectionHelper.putAllIfAbsent(types, typeRegistry.getTypes());
        return types.values();
    }

    @Override
    public GraphQLDocument getGraphQLDocument() {
        GraphQLDocument doc = new GraphQLDocument();
        List<GraphQLDefinition> defs = new ArrayList<>();
        defs.addAll(getTypeDefinitions().stream().map(_GraphQLTypeDefinition::deepClone).collect(Collectors.toList()));

        GraphQLObjectDefinition queryType = getObjDef(GraphQLOperationType.query);
        if (queryType != null) {
            defs.add(queryType);
        }

        GraphQLObjectDefinition mutationType = getObjDef(GraphQLOperationType.mutation);
        if (mutationType != null) {
            defs.add(mutationType);
        }

        GraphQLObjectDefinition subscriptionType = getObjDef(GraphQLOperationType.subscription);
        if (subscriptionType != null) {
            defs.add(subscriptionType);
        }

        doc.setDefinitions(defs);
        return doc;
    }

    private GraphQLObjectDefinition getObjDef(GraphQLOperationType opType) {
        List<GraphQLFieldDefinition> fields = getOperationDefinitions(opType);
        if (fields.isEmpty())
            return null;

        fields = fields.stream().map(GraphQLFieldDefinition::deepClone).collect(Collectors.toList());

        GraphQLObjectDefinition objDef = new GraphQLObjectDefinition();
        objDef.setExtension(true);
        objDef.setName(opType.getTypeName());
        objDef.setFields(fields);
        return objDef;
    }

}