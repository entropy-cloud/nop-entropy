package io.nop.biz.impl;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.graphql.core.ast.GraphQLInputDefinition;
import io.nop.graphql.core.ast.GraphQLInputFieldDefinition;
import io.nop.graphql.core.ast.GraphQLListType;
import io.nop.graphql.core.ast.GraphQLNamedType;
import io.nop.graphql.core.ast.GraphQLObjectDefinition;
import io.nop.graphql.core.ast.GraphQLTypeDefinition;
import io.nop.graphql.core.schema.TypeRegistry;
import io.nop.xlang.xdsl.DslModelParser;
import io.nop.xlang.xmeta.IObjMeta;
import io.nop.xlang.xmeta.SchemaLoader;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * EntityGraphQLInputTypeBuilder 的字段过滤、关系物化、自引用占位与命名冲突 fail-fast 单测。
 * fixture：_vfs/nop/test/fixture/TestSelfRef.xmeta（不走 model/ 目录，避免模块扫描注册）。
 * 依赖平台引导（VFS/类型系统），继承 JunitBaseTestCase。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE)
public class TestEntityGraphQLInputTypeBuilder extends io.nop.autotest.junit.JunitBaseTestCase {

    static IObjMeta loadSelfRefMeta() {
        // fixture 位于 fixture/ 目录（避开模块扫描注册），须经 DslModelParser 显式解析
        IResource resource = VirtualFileSystem.instance().getResource("/nop/test/fixture/TestSelfRef.xmeta");
        return (IObjMeta) new DslModelParser("/nop/schema/xmeta.xdef").parseFromResource(resource, true);
    }

    static Function<String, IObjMeta> resolver() {
        Map<String, IObjMeta> metas = new HashMap<>();
        metas.put("TestSelfRef", loadSelfRefMeta());
        metas.put("TestIndex", SchemaLoader.loadXMeta("/nop/test/model/TestIndex/TestIndex.xmeta"));
        return metas::get;
    }

    static EntityGraphQLInputTypeBuilder builder() {
        return new EntityGraphQLInputTypeBuilder(new TypeRegistry(), resolver());
    }

    /**
     * 字段过滤：insertable||updatable 的字段进入 Input；双 false 的 frozen 被排除；
     * ORM component 类型 extData 被排除。
     */
    @Test
    public void testFilterProps() {
        EntityGraphQLInputTypeBuilder builder = builder();
        GraphQLNamedType named = builder.buildInputType("TestSelfRef", loadSelfRefMeta());
        GraphQLInputDefinition def = (GraphQLInputDefinition) named.getResolvedType();

        Map<String, GraphQLInputFieldDefinition> fields = new HashMap<>();
        for (GraphQLInputFieldDefinition field : def.getFields()) {
            fields.put(field.getName(), field);
        }

        assertTrue(fields.containsKey("sid"), "insertable prop must be included");
        assertTrue(fields.containsKey("name"), "updatable prop must be included");
        assertTrue(!fields.containsKey("frozen"), "non-insertable non-updatable prop must be excluded");
        assertTrue(!fields.containsKey("extData"), "orm component prop must be excluded");
        assertEquals("String", fields.get("name").getType().toString());
    }

    /**
     * 关系物化：自引用 to-one/to-many 指向同一占位定义（不栈溢出），跨实体引用物化出 TestIndexInput。
     */
    @Test
    public void testSelfRefAndCrossRefMaterialize() {
        EntityGraphQLInputTypeBuilder builder = builder();
        GraphQLNamedType named = builder.buildInputType("TestSelfRef", loadSelfRefMeta());
        GraphQLInputDefinition def = (GraphQLInputDefinition) named.getResolvedType();

        Map<String, GraphQLInputFieldDefinition> fields = new HashMap<>();
        for (GraphQLInputFieldDefinition field : def.getFields()) {
            fields.put(field.getName(), field);
        }

        GraphQLNamedType parentType = (GraphQLNamedType) fields.get("parent").getType();
        assertEquals("TestSelfRefInput", parentType.getNamedTypeName(),
                "self to-one must reference the same input type name");

        GraphQLListType childrenType = (GraphQLListType) fields.get("children").getType();
        assertEquals("TestSelfRefInput", ((GraphQLNamedType) childrenType.getItemType()).getNamedTypeName(),
                "self to-many must be List<TestSelfRefInput>");

        GraphQLNamedType refType = (GraphQLNamedType) fields.get("refIndex").getType();
        assertEquals("TestIndexInput", refType.getNamedTypeName(),
                "cross-entity to-one must materialize {Ref}Input");

        GraphQLTypeDefinition indexInput = builder.getRegistryType("TestIndexInput");
        assertNotNull(indexInput, "referenced entity input must be materialized into registry");
        assertTrue(indexInput instanceof GraphQLInputDefinition);
    }

    /**
     * 命名冲突 fail-fast：同名类型已被注册为非 input 定义时必须抛错，不允许静默复用。
     */
    @Test
    public void testNameConflictFailsFast() {
        TypeRegistry registry = new TypeRegistry();
        GraphQLObjectDefinition objDef = new GraphQLObjectDefinition();
        objDef.setName("TestSelfRefInput");
        objDef.setFields(new ArrayList<>());
        registry.registerType(objDef);

        EntityGraphQLInputTypeBuilder builder = new EntityGraphQLInputTypeBuilder(registry, resolver());
        assertThrows(NopException.class, () -> builder.buildInputType("TestSelfRef", loadSelfRefMeta()));
    }

    /**
     * 同名复用：重复调用返回同一份已注册定义（多个动作共享）。
     */
    @Test
    public void testRepeatedBuildReusesRegisteredDefinition() {
        EntityGraphQLInputTypeBuilder builder = builder();
        GraphQLNamedType first = builder.buildInputType("TestSelfRef", loadSelfRefMeta());
        GraphQLNamedType second = builder.buildInputType("TestSelfRef", loadSelfRefMeta());
        assertTrue(first.getResolvedType() == second.getResolvedType(),
                "repeated build must reuse the same registered definition");
    }
}
