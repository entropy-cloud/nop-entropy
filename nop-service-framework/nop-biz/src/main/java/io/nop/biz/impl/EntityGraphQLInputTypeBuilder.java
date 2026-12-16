/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.biz.impl;

import io.nop.api.core.exceptions.NopException;
import io.nop.biz.BizErrors;
import io.nop.commons.util.StringHelper;
import io.nop.graphql.core.ast.GraphQLInputDefinition;
import io.nop.graphql.core.ast.GraphQLInputFieldDefinition;
import io.nop.graphql.core.ast.GraphQLListType;
import io.nop.graphql.core.ast.GraphQLNamedType;
import io.nop.graphql.core.ast.GraphQLType;
import io.nop.graphql.core.ast.GraphQLTypeDefinition;
import io.nop.graphql.core.schema.TypeRegistry;
import io.nop.graphql.core.schema.meta.ObjMetaToGraphQLDefinition;
import io.nop.graphql.core.utils.GraphQLNameHelper;
import io.nop.graphql.core.utils.GraphQLTypeHelper;
import io.nop.xlang.xmeta.IObjMeta;
import io.nop.xlang.xmeta.IObjPropMeta;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static io.nop.biz.BizErrors.ARG_BIZ_OBJ_NAME;
import static io.nop.biz.BizErrors.ARG_TYPE_NAME;
import static io.nop.graphql.core.GraphQLConstants.BIZ_OBJ_NAME_THIS_OBJ;

/**
 * 从实体 IObjMeta 推演 GraphQL input object type（{BizObjName}Input），用于把 CrudBizModel
 * patch 输入的 Map 标量在 schema 层替换为强类型。字段过滤规则与 crud-api 的 {Entity}InputBean
 * 同源（见 ai-dev/design/crud/graphql-crud-input-type-design.md）：insertable||updatable、
 * 排除复合字段、排除 component prop。
 * <p>
 * 物化语义：按语义名注册、被引用时创建；自引用实体先注册空占位定义再回填字段，杜绝构建递归。
 */
public class EntityGraphQLInputTypeBuilder {
    static final Logger LOG = LoggerFactory.getLogger(EntityGraphQLInputTypeBuilder.class);

    /**
     * 字符串前缀判定，避免对 nop-dao 的模块依赖（与 crud-api InputBean 模板的判定方式一致）
     */
    static final String ORM_COMPONENT_PACKAGE = "io.nop.orm.component.";

    static final String EXT_KIND_COMPONENT = "component";

    private final TypeRegistry typeRegistry;

    /**
     * bizObjName -&gt; IObjMeta 解析器，用于关系字段引用的其他实体。解析失败时关系字段记 warn 跳过。
     */
    private final Function<String, IObjMeta> objMetaResolver;

    public EntityGraphQLInputTypeBuilder(TypeRegistry typeRegistry, Function<String, IObjMeta> objMetaResolver) {
        this.typeRegistry = typeRegistry;
        this.objMetaResolver = objMetaResolver;
    }

    /**
     * 返回 bizObjName 对应的 input type named reference；定义不存在时从 objMeta 现场推演并按语义名注册。
     *
     * @param objMeta 当前 bizObj 的元模型；引用其他实体时经 objMetaResolver 解析
     */
    public GraphQLNamedType buildInputType(String bizObjName, IObjMeta objMeta) {
        String typeName = GraphQLNameHelper.getInputTypeName(bizObjName);

        GraphQLTypeDefinition existing = typeRegistry.getType(typeName);
        if (existing != null) {
            if (!(existing instanceof GraphQLInputDefinition)) {
                throw new NopException(BizErrors.ERR_BIZ_GRAPHQL_INPUT_TYPE_NAME_CONFLICT)
                        .param(ARG_BIZ_OBJ_NAME, bizObjName).param(ARG_TYPE_NAME, typeName)
                        .source(objMeta);
            }
            return namedType(typeName, (GraphQLInputDefinition) existing);
        }

        // 先注册空占位定义：自引用（如 parentId/children）通过命名引用指向已注册名，构建不再递归展开。
        // 占位必须携带空 fields 列表（debug 模式下 registerType 会立刻 toSource()）。
        GraphQLInputDefinition def = new GraphQLInputDefinition();
        def.setLocation(objMeta.getLocation());
        def.setName(typeName);
        def.setFields(new ArrayList<>());
        typeRegistry.registerType(def);

        def.setFields(buildFields(bizObjName, objMeta));
        return namedType(typeName, def);
    }

    private List<GraphQLInputFieldDefinition> buildFields(String bizObjName, IObjMeta objMeta) {
        List<GraphQLInputFieldDefinition> fields = new ArrayList<>();
        for (IObjPropMeta propMeta : objMeta.getProps()) {
            if (!isInputProp(propMeta))
                continue;

            GraphQLInputFieldDefinition field = buildField(bizObjName, propMeta);
            if (field != null)
                fields.add(field);
        }
        return fields;
    }

    boolean isInputProp(IObjPropMeta propMeta) {
        if (!propMeta.isInsertable() && !propMeta.isUpdatable())
            return false;

        // 忽略a.b.c复合字段与带命名空间的字段
        if (propMeta.getName().indexOf('.') >= 0 || propMeta.getName().indexOf(':') >= 0)
            return false;

        if (EXT_KIND_COMPONENT.equals(propMeta.prop_get("ext:kind")))
            return false;

        return !isOrmComponentType(propMeta);
    }

    private boolean isOrmComponentType(IObjPropMeta propMeta) {
        String typeName = propMeta.getType() == null ? null : propMeta.getType().getRawClass().getName();
        return typeName != null && typeName.startsWith(ORM_COMPONENT_PACKAGE);
    }

    /**
     * patch 输入语义下所有字段均可缺省，不产出 NonNull 类型。
     */
    private GraphQLInputFieldDefinition buildField(String thisObjName, IObjPropMeta propMeta) {
        GraphQLType type = buildFieldType(thisObjName, propMeta);
        if (type == null) {
            LOG.warn("nop.biz.ignore-entity-input-prop-without-type:objName={},propName={}",
                    thisObjName, propMeta.getName());
            return null;
        }

        GraphQLInputFieldDefinition field = new GraphQLInputFieldDefinition();
        field.setLocation(propMeta.getLocation());
        field.setName(propMeta.getName());
        field.setDescription(propMeta.getDescription());
        if (field.getDescription() == null)
            field.setDescription(propMeta.getDisplayName());
        field.setType(type);
        field.setJavaType(propMeta.getType());
        Integer propId = propMeta.getPropId();
        if (propId != null && propId > 0)
            field.setPropId(propId);
        return field;
    }

    private GraphQLType buildFieldType(String thisObjName, IObjPropMeta propMeta) {
        // props without a declared schema (plain typed fields) must fall through to
        // the simple-type path — isListSchema() would NPE on the null schema
        if (propMeta.getSchema() != null && propMeta.isListSchema()) {
            GraphQLType itemType = buildItemFieldType(thisObjName, propMeta);
            if (itemType == null)
                return null;
            return GraphQLTypeHelper.listType(itemType);
        }

        String refBizObjName = normalizeBizObjName(thisObjName, propMeta.getBizObjName());
        if (refBizObjName != null)
            return buildRefType(thisObjName, refBizObjName, propMeta);

        return buildSimpleType(thisObjName, propMeta);
    }

    private GraphQLType buildItemFieldType(String thisObjName, IObjPropMeta propMeta) {
        String itemBizObjName = normalizeBizObjName(thisObjName, propMeta.getItemBizObjName());
        if (itemBizObjName != null)
            return buildRefType(thisObjName, itemBizObjName, propMeta);

        return buildSimpleType(thisObjName, propMeta);
    }

    private GraphQLType buildSimpleType(String thisObjName, IObjPropMeta propMeta) {
        if (propMeta.getSchema() != null) {
            return ObjMetaToGraphQLDefinition.INSTANCE.toGraphQLType(thisObjName, propMeta.getSchema(), false,
                    typeRegistry, true);
        }
        if (propMeta.getType() != null) {
            return ObjMetaToGraphQLDefinition.INSTANCE.toGraphQLType(thisObjName,
                    schemaOfType(propMeta.getType()), false, typeRegistry, true);
        }
        return null;
    }

    private io.nop.xlang.xmeta.ISchema schemaOfType(io.nop.core.type.IGenericType type) {
        io.nop.xlang.xmeta.impl.SchemaImpl schema = new io.nop.xlang.xmeta.impl.SchemaImpl();
        schema.setType(type);
        return schema;
    }

    /**
     * 关系字段引用其他实体：递归物化 {Ref}Input。解析失败记 warn 并跳过字段（返回 null）。
     */
    private GraphQLType buildRefType(String thisObjName, String refBizObjName, IObjPropMeta propMeta) {
        IObjMeta refMeta = resolveObjMeta(refBizObjName);
        if (refMeta == null) {
            LOG.warn("nop.biz.ignore-entity-input-ref-without-meta:objName={},propName={},refObjName={}",
                    thisObjName, propMeta.getName(), refBizObjName);
            return null;
        }
        return buildInputType(refBizObjName, refMeta);
    }

    private IObjMeta resolveObjMeta(String bizObjName) {
        if (objMetaResolver == null)
            return null;
        return objMetaResolver.apply(bizObjName);
    }

    public GraphQLTypeDefinition getRegistryType(String typeName) {
        return typeRegistry.getType(typeName);
    }

    String normalizeBizObjName(String thisObjName, String bizObjName) {
        if (StringHelper.isEmpty(bizObjName))
            return null;
        if (BIZ_OBJ_NAME_THIS_OBJ.equals(bizObjName))
            return thisObjName;
        return bizObjName;
    }

    private GraphQLNamedType namedType(String name, GraphQLInputDefinition def) {
        GraphQLNamedType named = GraphQLTypeHelper.namedType(name);
        named.setResolvedType(def);
        return named;
    }
}
