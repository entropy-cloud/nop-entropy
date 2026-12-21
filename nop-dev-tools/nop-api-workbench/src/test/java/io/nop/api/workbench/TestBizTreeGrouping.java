/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench;

import io.nop.api.workbench.biz.ApiWorkbenchIntrospection;
import io.nop.graphql.core.ast.GraphQLArgumentDefinition;
import io.nop.graphql.core.ast.GraphQLFieldDefinition;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestBizTreeGrouping {

    private static GraphQLFieldDefinition op(String name, String opType) {
        GraphQLFieldDefinition def = new GraphQLFieldDefinition();
        def.setName(name);
        def.setOperationType(io.nop.graphql.core.ast.GraphQLOperationType.valueOf(opType));
        return def;
    }

    @Test
    void groupsByBizObjPrefix() {
        GraphQLFieldDefinition q1 = op("NopAuthUser__findPage", "query");
        GraphQLFieldDefinition q2 = op("NopAuthUser__get", "query");
        GraphQLFieldDefinition m1 = op("NopAuthRole__save", "mutation");

        List<Map<String, Object>> tree = ApiWorkbenchIntrospection.groupOperations(
                List.of(q1, q2), List.of(m1), List.of());

        assertEquals(2, tree.size());
        assertEquals("NopAuthRole", tree.get(0).get("bizObj"));
        assertEquals("NopAuthUser", tree.get(1).get("bizObj"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> userMethods = (List<Map<String, Object>>) tree.get(1).get("methods");
        assertEquals(2, userMethods.size());
        assertEquals("findPage", userMethods.get(0).get("name"));
        assertEquals("get", userMethods.get(1).get("name"));
        assertEquals("query", userMethods.get(0).get("opType"));
    }

    @Test
    void separatorlessOperationFallsBackToOpType() {
        List<Map<String, Object>> tree = ApiWorkbenchIntrospection.groupOperations(
                List.of(op("health", "query")), List.of(), List.of());
        assertEquals(1, tree.size());
        assertEquals("query", tree.get(0).get("bizObj"));
    }

    @Test
    void argsAreExposedWithTypeText() {
        GraphQLFieldDefinition def = op("Demo__echo", "query");
        GraphQLArgumentDefinition arg = new GraphQLArgumentDefinition();
        arg.setName("message");
        io.nop.graphql.core.ast.GraphQLNamedType strType = new io.nop.graphql.core.ast.GraphQLNamedType();
        strType.setName("String");
        arg.setType(strType);
        def.setArguments(List.of(arg));

        List<Map<String, Object>> tree = ApiWorkbenchIntrospection.groupOperations(
                List.of(def), List.of(), List.of());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> methods = (List<Map<String, Object>>) tree.get(0).get("methods");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> args = (List<Map<String, Object>>) methods.get(0).get("args");
        assertEquals(1, args.size());
        assertEquals("message", args.get(0).get("name"));
        assertTrue(String.valueOf(args.get(0).get("type")).toLowerCase().contains("string"));
    }

    @Test
    void typeTextHandlesNull() {
        assertEquals("Any", ApiWorkbenchIntrospection.typeText(null));
    }
}
