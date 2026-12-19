/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.biz.impl;

import io.nop.api.core.annotations.biz.BizActionArgKind;
import io.nop.api.core.annotations.biz.BizMakerCheckerMeta;
import io.nop.api.core.exceptions.NopException;
import io.nop.biz.decorator.IActionDecoratorCollector;
import io.nop.biz.model.BizActionArgModel;
import io.nop.biz.model.BizActionModel;
import io.nop.biz.model.BizLoaderModel;
import io.nop.biz.model.BizReturnModel;
import io.nop.commons.util.StringHelper;
import io.nop.core.context.action.IServiceAction;
import io.nop.core.lang.eval.IEvalAction;
import io.nop.core.lang.eval.IEvalScope;
import io.nop.core.type.IGenericType;
import io.nop.graphql.core.GraphQLConstants;
import io.nop.graphql.core.IDataFetcher;
import io.nop.graphql.core.IDataFetchingEnvironment;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLArgumentDefinition;
import io.nop.graphql.core.ast.GraphQLDefinition;
import io.nop.graphql.core.ast.GraphQLFieldDefinition;
import io.nop.graphql.core.ast.GraphQLInputDefinition;
import io.nop.graphql.core.ast.GraphQLInputFieldDefinition;
import io.nop.graphql.core.ast.GraphQLListType;
import io.nop.graphql.core.ast.GraphQLNamedType;
import io.nop.graphql.core.ast.GraphQLObjectDefinition;
import io.nop.graphql.core.ast.GraphQLType;
import io.nop.graphql.core.fetcher.BeanMethodBatchFetcher;
import io.nop.graphql.core.fetcher.ServiceActionFetcher;
import io.nop.graphql.core.reflection.ArgBuilders;
import io.nop.graphql.core.reflection.IServiceActionArgBuilder;
import io.nop.graphql.core.reflection.LazyGraphQLArgsNormalizer;
import io.nop.graphql.core.schema.GraphQLScalarType;
import io.nop.graphql.core.schema.TypeRegistry;
import io.nop.graphql.core.schema.meta.ObjMetaToGraphQLDefinition;
import io.nop.graphql.core.utils.GraphQLNameHelper;
import io.nop.graphql.core.utils.GraphQLTypeHelper;
import io.nop.xlang.xmeta.IObjMeta;
import io.nop.xlang.xmeta.ISchema;
import io.nop.xlang.xmeta.reflect.ReflectObjMetaParser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;

import static io.nop.graphql.core.GraphQLErrors.ARG_ACTION_NAME;
import static io.nop.graphql.core.GraphQLErrors.ARG_ARG_NAME;
import static io.nop.graphql.core.GraphQLErrors.ARG_METHOD_NAME;
import static io.nop.graphql.core.GraphQLErrors.ARG_OBJ_NAME;
import static io.nop.graphql.core.GraphQLErrors.ARG_TYPE;
import static io.nop.graphql.core.GraphQLErrors.ERR_GRAPHQL_ACTION_ARG_TYPE_NOT_OBJ_TYPE;
import static io.nop.graphql.core.GraphQLErrors.ERR_GRAPHQL_BATCH_LOAD_METHOD_MUST_RETURN_LIST;

public class BizModelToGraphQLDefinition {
    public static final BizModelToGraphQLDefinition INSTANCE = new BizModelToGraphQLDefinition();

    public GraphQLFieldDefinition toOperationDefinition(String bizObjName, BizActionModel actionModel,
                                                        TypeRegistry typeRegistry, List<IActionDecoratorCollector> collectors,
                                                        IServiceActionArgBuilder thisObjBuilder) {
        return toOperationDefinition(bizObjName, actionModel, typeRegistry, collectors, thisObjBuilder, null, null);
    }

    public GraphQLFieldDefinition toOperationDefinition(String bizObjName, BizActionModel actionModel,
                                                        TypeRegistry typeRegistry, List<IActionDecoratorCollector> collectors,
                                                        IServiceActionArgBuilder thisObjBuilder, IObjMeta objMeta,
                                                        Function<String, IObjMeta> objMetaResolver) {

        GraphQLFieldDefinition field = new GraphQLFieldDefinition();
        field.setLocation(actionModel.getLocation());
        String operationName = GraphQLNameHelper.getOperationName(bizObjName, actionModel.getName());
        field.setName(operationName);
        field.setOperationName(operationName);

        field.setDescription(actionModel.getDisplayName());
        field.setType(getType(bizObjName, actionModel, typeRegistry));
        field.setOperationType(actionModel.getOperationType());
        field.setAuth(actionModel.getAuth());
        List<GraphQLArgumentDefinition> args = getArgs(bizObjName, actionModel.getName(), actionModel.getArgs(),
                typeRegistry, objMeta, objMetaResolver);
        if (args != null)
            field.setArguments(args);

        IServiceAction action = buildAction(actionModel, thisObjBuilder);
        action = BizObjectBuildHelper.decorateAction(bizObjName, action, actionModel, collectors);

        field.setServiceAction(action);
        if (action != null)
            field.setFetcher(new ServiceActionFetcher(action));

        if (actionModel.getMakerChecker() != null) {
            String tryMethod = actionModel.getMakerChecker().getTryMethod();
            String cancelMethod = actionModel.getMakerChecker().getCancelMethod();
            BizMakerCheckerMeta meta = new BizMakerCheckerMeta(tryMethod, cancelMethod);
            field.setMakerCheckerMeta(meta);
        }

        if (actionModel.getArgsNormalizer() != null) {
            field.setArgsNormalizer(new LazyGraphQLArgsNormalizer(actionModel.getArgsNormalizer()));
        }
        return field;
    }

    public GraphQLFieldDefinition toBuilder(String thisObjName, BizLoaderModel loaderModel, TypeRegistry typeRegistry) {
        GraphQLFieldDefinition field = new GraphQLFieldDefinition();
        field.setLocation(loaderModel.getLocation());
        field.setName(loaderModel.getName());
        field.setType(getLoaderType(thisObjName, loaderModel, typeRegistry));
        List<GraphQLArgumentDefinition> args = getArgs(thisObjName, loaderModel.getName(), loaderModel.getArgs(),
                typeRegistry);
        if (args != null)
            field.setArguments(args);

        IDataFetcher fetcher = buildFetcher(thisObjName, loaderModel, typeRegistry);
        field.setFetcher(fetcher);
        field.setAutoCreate(loaderModel.isAutoCreateField());
        // P1-2.6-007：loader 路径 auth 装配（与 toOperationDefinition 的 action 路径对齐）。
        // 无 <auth> 声明时保持 null——loader 不补缺省权限（缺省回填过严，收敛裁定见 plan 2378）。
        field.setAuth(loaderModel.getAuth());

        if (!StringHelper.isEmpty(loaderModel.getArgsNormalizer()))
            field.setArgsNormalizer(new LazyGraphQLArgsNormalizer(loaderModel.getArgsNormalizer()));

        return field;
    }

    public IServiceAction buildAction(BizActionModel actionModel, IServiceActionArgBuilder thisObjBuilder) {
        IEvalAction source = actionModel.getSource();
        if (source == null)
            return null;

        // 保持参数获取顺序
        Map<String, IServiceActionArgBuilder> argBuilders = new LinkedHashMap<>();
        for (BizActionArgModel arg : actionModel.getArgs()) {
            IServiceActionArgBuilder argBuilder = getArgBuilder(arg.getKind(), arg.getName(), arg.getType());
            argBuilders.put(arg.getName(), argBuilder);
        }
        argBuilders.put(GraphQLConstants.VAR_THIS_OBJ, thisObjBuilder);
        return new EvalServiceAction(source, argBuilders);
    }

    IDataFetcher buildFetcher(String bizObjName, BizLoaderModel loaderModel, TypeRegistry typeRegistry) {
        IEvalAction source = loaderModel.getSource();
        if (source == null)
            source = ctx -> null;

        Map<String, Function<IDataFetchingEnvironment, Object>> argBuilders = new LinkedHashMap<>();
        BizActionArgModel contextSourceArg = null;
        for (BizActionArgModel arg : loaderModel.getArgs()) {
            if (arg.getKind() == BizActionArgKind.ContextSource)
                contextSourceArg = arg;

            Function<IDataFetchingEnvironment, Object> argBuilder = getFetcherArg(arg.getKind(), arg.getName(),
                    arg.getType());
            argBuilders.put(arg.getName(), argBuilder);
        }

        if (contextSourceArg != null && contextSourceArg.getType() != null && contextSourceArg.getType().isCollectionLike()) {
            // 如果是集合类型的参数，则表示这是一个BatchLoader
            if (!loaderModel.isReturnList()) {
                throw new NopException(ERR_GRAPHQL_BATCH_LOAD_METHOD_MUST_RETURN_LIST).source(loaderModel)
                        .param(ARG_OBJ_NAME, bizObjName).param(ARG_METHOD_NAME, loaderModel.getName());
            }
            int sourceIndex = loaderModel.getArgs().indexOf(contextSourceArg);
            String loaderName = bizObjName + "@" + loaderModel.getName();

            List<Function<IDataFetchingEnvironment, Object>> argsList = loaderModel.getArgs()
                    .stream().map(arg -> argBuilders.get(arg.getName()))
                    .collect(Collectors.toList());

            return new BeanMethodBatchFetcher(loaderName, newFetcher(source, loaderModel), argsList, sourceIndex);
        }
        return new EvalActionDataFetcher(source, argBuilders);
    }

    private static BiFunction<Object[], IGraphQLExecutionContext, Object> newFetcher(IEvalAction source, BizLoaderModel loaderModel) {
        return (args, ctx) -> {
            IEvalScope scope = loaderModel.newEvalScope(args, ctx.getEvalScope());
            return source.invoke(scope);
        };
    }

    IServiceActionArgBuilder getArgBuilder(BizActionArgKind kind, String name, IGenericType type) {
        if (kind == BizActionArgKind.RequestBean) {
            return ArgBuilders.getActionRequest(type);
        } else if (kind == BizActionArgKind.FieldSelection) {
            return ArgBuilders.getSelection();
        } else if (kind == BizActionArgKind.ServiceContext) {
            return ArgBuilders.getContext();
        } else {
            return ArgBuilders.getActionArgFromRequest(name, type);
        }
    }

    Function<IDataFetchingEnvironment, Object> getFetcherArg(BizActionArgKind kind, String name, IGenericType type) {
        if (kind == null) {
            return ArgBuilders.getArg(name, type);
        }
        switch (kind) {
            case ContextRoot:
                return IDataFetchingEnvironment::getRoot;
            case ContextSource:
                return IDataFetchingEnvironment::getSource;
            case Cache:
                return IDataFetchingEnvironment::getCache;
            case ServiceContext:
                return IDataFetchingEnvironment::getServiceContext;
            case FieldSelection:
                return IDataFetchingEnvironment::getSelectionBean;
            case RequestBean:
                return ArgBuilders.getArgsAsBean(type);
        }
        return ArgBuilders.getArg(name, type);
    }

    List<GraphQLArgumentDefinition> getArgs(String thisObjName, String actionName, List<BizActionArgModel> bizArgs,
                                            TypeRegistry typeRegistry) {
        return getArgs(thisObjName, actionName, bizArgs, typeRegistry, null, null);
    }

    List<GraphQLArgumentDefinition> getArgs(String thisObjName, String actionName, List<BizActionArgModel> bizArgs,
                                            TypeRegistry typeRegistry, IObjMeta objMeta,
                                            Function<String, IObjMeta> objMetaResolver) {
        if (bizArgs == null || bizArgs.isEmpty())
            return null;

        EntityGraphQLInputTypeBuilder inputTypeBuilder = buildInputTypeBuilder(typeRegistry, objMetaResolver);

        List<GraphQLArgumentDefinition> args = new ArrayList<>(bizArgs.size());
        for (BizActionArgModel bizArg : bizArgs) {
            BizActionArgKind kind = bizArg.getKind();
            if (kind == BizActionArgKind.RequestBean) {
                return getRequestBeanArgTypes(thisObjName, actionName, bizArg, typeRegistry);
            } else if (kind == null) {
                GraphQLType type = getArgType(thisObjName, bizArg, typeRegistry, inputTypeBuilder, objMeta);
                GraphQLArgumentDefinition argDef = new GraphQLArgumentDefinition();
                argDef.setName(bizArg.getName());
                argDef.setType(type);
                argDef.setMandatory(bizArg.isMandatory());
                argDef.setSchema(bizArg.getSchema());
                argDef.setJavaType(bizArg.getType());
                args.add(argDef);
            }
        }
        return args;
    }

    private EntityGraphQLInputTypeBuilder buildInputTypeBuilder(TypeRegistry typeRegistry,
                                                                Function<String, IObjMeta> objMetaResolver) {
        if (objMetaResolver == null)
            return null;
        return new EntityGraphQLInputTypeBuilder(typeRegistry, objMetaResolver);
    }

    private List<GraphQLArgumentDefinition> getRequestBeanArgTypes(String thisObjName, String actionName,
                                                                   BizActionArgModel argModel, TypeRegistry registry) {
        GraphQLType type = getArgType(thisObjName, argModel, registry);
        if (!(type instanceof GraphQLNamedType)) {
            throw new NopException(ERR_GRAPHQL_ACTION_ARG_TYPE_NOT_OBJ_TYPE).source(argModel).param(ARG_ACTION_NAME, actionName)
                    .param(ARG_ARG_NAME, argModel.getName()).param(ARG_TYPE, type);
        }

        GraphQLDefinition def = registry.getType(type.toString());
        if (!(def instanceof GraphQLObjectDefinition)) {
            throw new NopException(ERR_GRAPHQL_ACTION_ARG_TYPE_NOT_OBJ_TYPE).source(argModel).param(ARG_ACTION_NAME, actionName)
                    .param(ARG_ARG_NAME, argModel.getName()).param(ARG_TYPE, type);
        }

        List<GraphQLArgumentDefinition> argDefs = new ArrayList<>();
        if (def instanceof GraphQLObjectDefinition) {
            GraphQLObjectDefinition objDef = (GraphQLObjectDefinition) def;
            for (GraphQLFieldDefinition field : objDef.getFields()) {
                String propName = field.getName();
                GraphQLType graphqlType = field.getType().deepClone();
                GraphQLArgumentDefinition argDef = buildArgDef(propName, graphqlType);
                ISchema schema = getFieldSchema(field);
                argDef.setMandatory(isFieldMandatory(field));
                argDef.setSchema(schema);
                argDef.setJavaType(field.getJavaType());
                argDefs.add(argDef);
            }
        } else {
            GraphQLInputDefinition objDef = (GraphQLInputDefinition) def;
            for (GraphQLInputFieldDefinition field : objDef.getFields()) {
                String propName = field.getName();
                GraphQLType graphQLType = field.getType().deepClone();
                GraphQLArgumentDefinition argDef = buildArgDef(propName, graphQLType);
                ISchema schema = getInputSchema(field);
                argDef.setMandatory(isInputMandatory(field));
                argDef.setSchema(schema);
                argDef.setJavaType(field.getJavaType());
                argDefs.add(argDef);
            }
        }
        return argDefs;
    }

    private boolean isFieldMandatory(GraphQLFieldDefinition field) {
        if (field.getPropMeta() != null) {
            return field.getPropMeta().isMandatory();
        }
        if (field.getBeanPropMeta() != null)
            return field.getBeanPropMeta().mandatory();
        return false;
    }

    ISchema getFieldSchema(GraphQLFieldDefinition field) {
        if (field.getPropMeta() != null) {
            ISchema schema = field.getPropMeta().getSchema();
            if (schema != null)
                return schema;
        }

        if (field.getBeanPropMeta() != null)
            return ReflectObjMetaParser.INSTANCE.buildSchemaFromPropMeta(field.getBeanPropMeta());

        return null;
    }

    private boolean isInputMandatory(GraphQLInputFieldDefinition field) {
        if (field.getPropMeta() != null) {
            return field.getPropMeta().isMandatory();
        }
        if (field.getBeanPropMeta() != null)
            return field.getBeanPropMeta().mandatory();
        return false;
    }

    ISchema getInputSchema(GraphQLInputFieldDefinition field) {
        if (field.getPropMeta() != null) {
            ISchema schema = field.getPropMeta().getSchema();
            if (schema != null)
                return schema;
        }

        if (field.getBeanPropMeta() != null)
            return ReflectObjMetaParser.INSTANCE.buildSchemaFromPropMeta(field.getBeanPropMeta());
        return null;
    }

    GraphQLType getType(String thisObjName, BizActionModel actionModel, TypeRegistry typeRegistry) {
        BizReturnModel returnModel = actionModel.getReturn();
        if (returnModel == null)
            return GraphQLTypeHelper.scalarType(GraphQLScalarType.Void);

        GraphQLType type = GraphQLTypeHelper.parseType(returnModel.getLocation(),
                (String) returnModel.prop_get(GraphQLConstants.ATTR_GRAPHQL_TYPE), typeRegistry);

        if (type != null) {
            if (returnModel.isMandatory())
                type = GraphQLTypeHelper.nonNullType(type);
            return type;
        }

        ISchema schema = returnModel.getSchema();
        if (schema == null)
            return GraphQLTypeHelper.scalarType(GraphQLScalarType.String);

        return ObjMetaToGraphQLDefinition.INSTANCE.toGraphQLType(thisObjName, schema, returnModel.isMandatory(),
                typeRegistry, false);
    }

    GraphQLType getLoaderType(String thisObjName, BizLoaderModel loaderModel, TypeRegistry typeRegistry) {
        BizReturnModel returnModel = loaderModel.getReturn();
        if (returnModel == null)
            return null;

        GraphQLType type = GraphQLTypeHelper.parseType(returnModel.getLocation(),
                (String) returnModel.prop_get(GraphQLConstants.ATTR_GRAPHQL_TYPE), typeRegistry);

        if (type != null)
            return type;

        ISchema schema = returnModel.getSchema();
        if (schema == null)
            return null;

        return ObjMetaToGraphQLDefinition.INSTANCE.toGraphQLType(thisObjName, schema, returnModel.isMandatory(),
                typeRegistry, false);
    }

    private GraphQLArgumentDefinition buildArgDef(String name, GraphQLType type) {
        GraphQLArgumentDefinition argDef = new GraphQLArgumentDefinition();
        argDef.setName(name);
        argDef.setType(type);
        return argDef;
    }

    GraphQLType getArgType(String thisObjName, BizActionArgModel argModel, TypeRegistry registry) {
        return getArgType(thisObjName, argModel, registry, null, null);
    }

    GraphQLType getArgType(String thisObjName, BizActionArgModel argModel, TypeRegistry registry,
                           EntityGraphQLInputTypeBuilder inputTypeBuilder, IObjMeta objMeta) {
        GraphQLType type = GraphQLTypeHelper.parseType(argModel.getLocation(),
                (String) argModel.prop_get(GraphQLConstants.ATTR_GRAPHQL_TYPE), registry);
        if (type != null) {
            if (argModel.isMandatory()) {
                type = GraphQLTypeHelper.nonNullType(type);
            }
            return type;
        }

        ISchema schema = argModel.getSchema();
        if (schema == null)
            return null;

        // 实体 patch 输入判定：arg 声明了 bizObjName（list schema 从 itemSchema 取）且 Java/type 为
        // Map/List<Map> 时，Map 标量替换为按需物化的 {BizObjName}Input（见
        // ai-dev/design/crud/graphql-crud-input-type-design.md）。javaType 保持 Map，运行时宽松灌入不变。
        if (inputTypeBuilder != null && isMapLikeType(argModel.getType())
                && isEntityPatchArg(argModel, schema)) {
            GraphQLType entityType = getEntityInputType(thisObjName, schema, inputTypeBuilder, objMeta);
            if (entityType != null) {
                if (argModel.isMandatory()) {
                    entityType = GraphQLTypeHelper.nonNullType(entityType);
                }
                return entityType;
            }
        }

        return ObjMetaToGraphQLDefinition.INSTANCE.toGraphQLType(thisObjName, schema, argModel.isMandatory(), registry, true);
    }

    /**
     * arg schema 的 bizObjName 判定：根 schema 优先，list schema 回退 itemSchema（覆盖 List&lt;Map&gt; 形态）。
     */
    private String getArgBizObjName(ISchema schema) {
        if (!StringHelper.isEmpty(schema.getBizObjName()))
            return schema.getBizObjName();
        ISchema itemSchema = schema.getItemSchema();
        if (itemSchema != null && !StringHelper.isEmpty(itemSchema.getBizObjName()))
            return itemSchema.getBizObjName();
        return null;
    }

    /**
     * 实体 patch 输入参数判定：显式声明 schema bizObjName，或参数名属于 CRUD patch 语义
     * （data/common）。明文白名单避免把任意 Map 参数误判为实体输入。
     */
    static final Set<String> ENTITY_PATCH_ARG_NAMES = Set.of("data", "common");

    private boolean isEntityPatchArg(BizActionArgModel argModel, ISchema schema) {
        if (!StringHelper.isEmpty(getArgBizObjName(schema)))
            return true;
        return ENTITY_PATCH_ARG_NAMES.contains(argModel.getName());
    }

    /**
     * 显式声明（schema bizObjName）优先；未声明时按本设计缺省规则推演：
     * arg 为 Map 且所属 bizObj 存在 objMeta（实体 bizObj）→ 物化为该实体的 {Obj}Input。
     * 非实体 bizObj（无 objMeta）或自定义动作语义不明的场景仍保持 Map 标量。
     */
    private GraphQLType getEntityInputType(String thisObjName, ISchema schema,
                                           EntityGraphQLInputTypeBuilder inputTypeBuilder, IObjMeta objMeta) {
        if (objMeta == null)
            return null;

        String bizObjName = getArgBizObjName(schema);
        if (StringHelper.isEmpty(bizObjName)) {
            bizObjName = thisObjName;
        } else if (GraphQLConstants.BIZ_OBJ_NAME_THIS_OBJ.equals(bizObjName)) {
            bizObjName = thisObjName;
        }
        return inputTypeBuilder.buildInputType(bizObjName, objMeta);
    }

    /**
     * 反射路径入口：把已构建的 action 字段中 patch 类 Map arg 替换为实体 {Obj}Input。
     * 与 xbiz 路径共用同一判定（Map like + 参数名白名单 + 所属 bizObj 有 objMeta）。
     */
    public static void applyEntityInputTypes(GraphQLFieldDefinition field, String bizObjName, IObjMeta objMeta,
                                             Function<String, IObjMeta> objMetaResolver, TypeRegistry typeRegistry) {
        if (field == null || objMeta == null || field.getArguments() == null)
            return;
        TypeRegistry registry = typeRegistry == null ? new TypeRegistry() : typeRegistry;
        EntityGraphQLInputTypeBuilder builder = new EntityGraphQLInputTypeBuilder(registry, objMetaResolver);
        for (GraphQLArgumentDefinition arg : field.getArguments()) {
            if (!ENTITY_PATCH_ARG_NAMES.contains(arg.getName()))
                continue;
            if (!isMapArtifactArg(arg))
                continue;
            GraphQLType entityType = builder.buildInputType(bizObjName, objMeta);
            if (entityType != null) {
                // List<Map> 形态（batchModify.data）必须保留 list 包装
                if (isListArgType(arg))
                    entityType = GraphQLTypeHelper.listType(entityType);
                if (arg.isMandatory())
                    entityType = GraphQLTypeHelper.nonNullType(entityType);
                arg.setType(entityType);
            }
        }
    }

    /**
     * 反射路径的 arg 不携带 javaType：Map 判定回退到 GraphQL 标量名（Map / List<Map>）。
     */
    private static boolean isMapArtifactArg(GraphQLArgumentDefinition arg) {
        if (isMapLikeType(arg.getJavaType()))
            return true;
        GraphQLType type = arg.getType() == null ? null : arg.getType().getNullableType();
        if (type instanceof GraphQLListType) {
            GraphQLType item = ((GraphQLListType) type).getType();
            if (item != null)
                type = item.getNullableType();
        }
        return type instanceof GraphQLNamedType
                && ((GraphQLNamedType) type).getScalarType() == GraphQLScalarType.Map;
    }

    private static boolean isListArgType(GraphQLArgumentDefinition arg) {
        IGenericType javaType = arg.getJavaType();
        if (javaType != null && (javaType.isCollectionLike() || javaType.isArray()))
            return true;
        GraphQLType type = arg.getType() == null ? null : arg.getType().getNullableType();
        return type instanceof GraphQLListType;
    }

    static boolean isMapLikeType(IGenericType type) {
        if (type == null)
            return false;
        if (isMapRawType(type))
            return true;
        if (type.isCollectionLike() || type.isArray()) {
            IGenericType component = type.getComponentType();
            return component != null && isMapRawType(component);
        }
        return false;
    }

    private static boolean isMapRawType(IGenericType type) {
        Class<?> rawClass = type.getRawClass();
        return rawClass != null && Map.class.isAssignableFrom(rawClass);
    }
}
