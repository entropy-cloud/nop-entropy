/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench.biz;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.workbench.ApiWorkbenchErrors;
import io.nop.graphql.core.ast.GraphQLArgumentDefinition;
import io.nop.graphql.core.ast.GraphQLDocument;
import io.nop.graphql.core.ast.GraphQLFieldDefinition;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Introspection over the local application (design D-06): the merged GraphQL SDL
 * and the Biz operation tree derived from the schema loader's operation
 * definitions (grouped by the {@code BizObj__method} naming convention).
 */
public class ApiWorkbenchIntrospection {
    private static final String OP_SEPARATOR = "__";

    @Inject
    protected IGraphQLEngine graphQLEngine;

    /**
     * Merged SDL of the local application. Never mutates the shared schema
     * document; size is capped by the module response limit.
     */
    public String schemaText() {
        if (graphQLEngine == null)
            throw new NopException(ApiWorkbenchErrors.ERR_API_WORKBENCH_NOT_SUPPORTED);
        GraphQLDocument document = graphQLEngine.getSchemaLoader().getGraphQLDocument();
        if (document == null)
            throw new NopException(ApiWorkbenchErrors.ERR_API_WORKBENCH_NOT_SUPPORTED);
        return document.toSource();
    }

    /**
     * Biz operation tree: {@code [{bizObj, methods:[{name, opType, args, returnType, description}]}]}.
     * Operations whose name carries no {@code BizObj__method} separator are skipped.
     */
    public List<Map<String, Object>> bizTree() {
        if (graphQLEngine == null)
            throw new NopException(ApiWorkbenchErrors.ERR_API_WORKBENCH_NOT_SUPPORTED);
        return groupOperations(graphQLEngine.getSchemaLoader().getOperationDefinitions(GraphQLOperationType.query),
                graphQLEngine.getSchemaLoader().getOperationDefinitions(GraphQLOperationType.mutation),
                graphQLEngine.getSchemaLoader().getOperationDefinitions(GraphQLOperationType.subscription));
    }

    public static List<Map<String, Object>> groupOperations(List<GraphQLFieldDefinition> queries,
                                                            List<GraphQLFieldDefinition> mutations,
                                                            List<GraphQLFieldDefinition> subscriptions) {
        Map<String, Map<String, Object>> tree = new TreeMap<>();
        collect(tree, queries, "query");
        collect(tree, mutations, "mutation");
        collect(tree, subscriptions, "subscription");

        List<Map<String, Object>> ret = new ArrayList<>(tree.size());
        for (Map.Entry<String, Map<String, Object>> entry : tree.entrySet()) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> methods = (List<Map<String, Object>>) entry.getValue().get("methods");
            methods.sort((a, b) -> String.valueOf(a.get("name")).compareTo(String.valueOf(b.get("name"))));
            Map<String, Object> obj = new LinkedHashMap<>();
            obj.put("bizObj", entry.getKey());
            obj.put("methods", methods);
            ret.add(obj);
        }
        return ret;
    }

    private static void collect(Map<String, Map<String, Object>> tree,
                                List<GraphQLFieldDefinition> operations, String fallbackObj) {
        if (operations == null)
            return;
        for (GraphQLFieldDefinition operation : operations) {
            String name = operation.getName();
            int pos = name.indexOf(OP_SEPARATOR);
            String bizObj = pos > 0 ? name.substring(0, pos) : fallbackObj;
            String method = pos > 0 ? name.substring(pos + OP_SEPARATOR.length()) : name;

            Map<String, Object> methodMap = new LinkedHashMap<>();
            methodMap.put("name", method);
            methodMap.put("operationId", name);
            methodMap.put("opType", String.valueOf(operation.getOperationType()).toLowerCase());
            methodMap.put("returnType", typeText(operation.getType()));
            methodMap.put("description", operation.getDescription());

            List<Map<String, Object>> args = new ArrayList<>();
            if (operation.getArguments() != null) {
                for (GraphQLArgumentDefinition arg : operation.getArguments()) {
                    Map<String, Object> argMap = new LinkedHashMap<>();
                    argMap.put("name", arg.getName());
                    argMap.put("type", typeText(arg.getType()));
                    argMap.put("description", arg.getDescription());
                    args.add(argMap);
                }
            }
            methodMap.put("args", args);

            Map<String, Object> obj = tree.computeIfAbsent(bizObj, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("bizObj", k);
                m.put("methods", new ArrayList<Map<String, Object>>());
                return m;
            });
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> methods = (List<Map<String, Object>>) obj.get("methods");
            methods.add(methodMap);
        }
    }

    public static String typeText(io.nop.graphql.core.ast.GraphQLType type) {
        return type == null ? "Any" : type.toSource();
    }

    int getMaxSchemaBytes() {
        return AppConfig.getConfigProvider().getConfigValue(
                "nop.api-workbench.proxy.max-response-bytes", 10 * 1024 * 1024);
    }
}
