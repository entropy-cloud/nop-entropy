/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.collect.ActuatorGraphQLCollector;
import io.nop.actuator.endpoint.NopActuatorGraphQLOperationsEndpoint;
import io.nop.actuator.model.NopActuatorOperationListResult;
import io.nop.actuator.model.NopActuatorOperationInfo;
import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.actuator.support.OutputBudget;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.auth.ActionAuthMeta;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.MultiCsvSet;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLArgumentDefinition;
import io.nop.graphql.core.ast.GraphQLFieldDefinition;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import io.nop.graphql.core.schema.IGraphQLSchemaLoader;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GraphQL operations endpoint: delivered operations visible with auth metadata, stable ordering, paging,
 * empty filters, opType semantics and the collector's malformed/truncated/permission-set branches.
 */
@NopTestConfig(enableActionAuth = OptionalBoolean.FALSE,
        testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
@NopTestProperty(name = "nop.actuator.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.capabilities.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.models.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.model.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.beans.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.config.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.graphql-schema.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.graphql-operations.enabled", value = "true")
public class TestActuatorGraphQLOperationsEndpoint extends JunitBaseTestCase {
    @Inject
    IGraphQLEngine graphQLEngine;

    private final AtomicInteger userSeq = new AtomicInteger();

    @Test
    public void testDeliveredOperationsVisible() {
        Map<String, Object> data = data(execute(Map.of("bizObjName", "NopActuator", "limit", 200)));
        List<String> names = new ArrayList<>();
        for (Map<String, Object> operation : list(data.get("operations"))) {
            names.add((String) operation.get("name"));
            Map<String, Object> auth = map(operation.get("auth"));
            assertTrue(((List<?>) auth.get("roles")).containsAll(List.of("admin", "nop-admin")),
                    "actuator operations must declare the admin roles: " + operation.get("name"));
            for (Map<String, Object> arg : list(operation.get("args"))) {
                assertFalse(arg.containsKey("defaultValue"), "argument defaults must not be returned");
            }
        }
        assertTrue(names.containsAll(List.of(
                "NopActuator__capabilities", "NopActuator__models", "NopActuator__model",
                "NopActuator__beans", "NopActuator__config", "NopActuator__graphqlSchema",
                "NopActuator__graphqlOperations")), names.toString());
    }

    @Test
    public void testStableOrdering() {
        Map<String, Object> data = data(execute(Map.of("limit", 200)));
        List<Map<String, Object>> operations = list(data.get("operations"));
        List<String> order = List.of("query", "mutation", "subscription");
        int lastType = -1;
        String lastName = null;
        for (Map<String, Object> operation : operations) {
            int type = order.indexOf(operation.get("operationType"));
            assertTrue(type >= lastType, "operation types must follow the fixed order");
            if (type == lastType && lastName != null)
                assertTrue(lastName.compareTo((String) operation.get("name")) < 0, "names must be ascending");
            lastType = type;
            lastName = (String) operation.get("name");
        }
    }

    @Test
    public void testPaging() {
        List<String> all = new ArrayList<>();
        String cursor = null;
        do {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("limit", 2);
            if (cursor != null)
                args.put("cursor", cursor);
            Map<String, Object> data = data(execute(args));
            List<Map<String, Object>> operations = list(data.get("operations"));
            assertTrue(operations.size() <= 2);
            for (Map<String, Object> operation : operations) {
                all.add((String) operation.get("name"));
            }
            cursor = (String) map(data.get("meta")).get("nextCursor");
        } while (cursor != null);

        assertEquals(new java.util.LinkedHashSet<>(all).size(), all.size(), "no duplicate across pages");
        assertEquals(((Number) data(execute(Map.of("limit", 1000))).get("total")).intValue(), all.size());
    }

    @Test
    public void testEmptyFilters() {
        Map<String, Object> subscription = data(execute(Map.of("opType", "subscription")));
        assertTrue(list(subscription.get("operations")).isEmpty());
        assertEquals(0, ((Number) subscription.get("total")).intValue());

        Map<String, Object> unknownObj = data(execute(Map.of("bizObjName", "NoSuchBizObject")));
        assertTrue(list(unknownObj.get("operations")).isEmpty());
        assertEquals(0, ((Number) unknownObj.get("total")).intValue());
    }

    @Test
    public void testOpTypeSemantics() {
        assertEquals("nop.err.actuator.invalid-argument", errorCodeOf(Map.of("opType", "bogus")));
        assertEquals(null, NopActuatorGraphQLOperationsEndpoint.normalizeOpType(""));
        assertEquals(null, NopActuatorGraphQLOperationsEndpoint.normalizeOpType(null));
        assertEquals("query", NopActuatorGraphQLOperationsEndpoint.normalizeOpType(" query "));

        int all = ((Number) data(execute(Map.of("limit", 1000))).get("total")).intValue();
        int empty = ((Number) data(execute(Map.of("opType", "", "limit", 1000))).get("total")).intValue();
        assertEquals(all, empty, "an empty opType means all types");
    }

    @Test
    public void testCollectorMalformedTruncatedAndPermissionSets() {
        GraphQLFieldDefinition malformed = new GraphQLFieldDefinition();
        malformed.setName("NoSeparator");

        GraphQLFieldDefinition manyArgs = new GraphQLFieldDefinition();
        manyArgs.setName("Obj__manyArgs");
        List<GraphQLArgumentDefinition> args = new ArrayList<>();
        for (int i = 0; i < 65; i++) {
            GraphQLArgumentDefinition arg = new GraphQLArgumentDefinition();
            arg.setName("a" + i);
            args.add(arg);
        }
        manyArgs.setArguments(args);

        GraphQLFieldDefinition secured = new GraphQLFieldDefinition();
        secured.setName("Obj__secured");
        ActionAuthMeta auth = new ActionAuthMeta();
        auth.setPermissions(MultiCsvSet.fromText("p1,p2|p3"));
        auth.setRoles(new LinkedHashSet<>(List.of("admin")));
        secured.setAuth(auth);

        IGraphQLSchemaLoader loader = (IGraphQLSchemaLoader) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class[]{IGraphQLSchemaLoader.class}, (p, method, callArgs) -> {
                    switch (method.getName()) {
                        case "getOperationDefinitions":
                            return callArgs[0] == GraphQLOperationType.query
                                    ? List.of(malformed, manyArgs, secured) : List.of();
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });

        NopActuatorResultMeta meta = new NopActuatorResultMeta();
        meta.setEndpoint("graphqlOperations");
        NopActuatorOperationListResult result = new ActuatorGraphQLCollector().collectOperations(
                new OutputBudget(1024 * 1024), meta, loader, null, null, 10, null);

        assertEquals(2, result.getTotal(), "the malformed operation is skipped, not counted");
        assertTrue(meta.getWarnings().contains("malformed-operation-name"));
        assertTrue(meta.getWarnings().contains("args-truncated"));

        NopActuatorOperationInfo many = result.getOperations().stream()
                .filter(o -> "Obj__manyArgs".equals(o.getName())).findFirst().orElseThrow();
        assertEquals(64, many.getArgs().size());

        NopActuatorOperationInfo securedInfo = result.getOperations().stream()
                .filter(o -> "Obj__secured".equals(o.getName())).findFirst().orElseThrow();
        List<List<String>> permissionSets = securedInfo.getAuth().getPermissionSets();
        assertEquals(2, permissionSets.size());
        Set<String> flat = new java.util.HashSet<>();
        permissionSets.forEach(flat::addAll);
        assertEquals(Set.of("p1", "p2", "p3"), flat);
        assertTrue(permissionSets.get(0).containsAll(List.of("p1", "p2")));
        assertEquals(List.of("p3"), permissionSets.get(1));
    }

    private TestUserContext admin() {
        return new TestUserContext("gql-ops-admin-" + userSeq.incrementAndGet(), "admin");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> data(ApiResponse<?> response) {
        assertEquals(0, response.getStatus(), "expected success: " + response);
        return (Map<String, Object>) response.getData();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(Object value) {
        assertNotNull(value);
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> list(Object value) {
        assertNotNull(value);
        return (List<Map<String, Object>>) value;
    }

    private String errorCodeOf(Map<String, Object> args) {
        try {
            ApiResponse<?> response = execute(args);
            return response.getStatus() == 0 ? null : response.getCode();
        } catch (NopException e) {
            return e.getErrorCode();
        }
    }

    private ApiResponse<?> execute(Map<String, Object> args) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(new LinkedHashMap<>(args));
        IGraphQLExecutionContext context = graphQLEngine.newRpcContext(GraphQLOperationType.query,
                "NopActuator__graphqlOperations", request);
        context.getServiceContext().setUserContext(admin());
        return graphQLEngine.executeRpc(context);
    }
}
