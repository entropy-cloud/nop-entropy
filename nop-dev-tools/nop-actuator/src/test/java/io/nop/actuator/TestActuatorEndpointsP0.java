/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.endpoint.IActuatorEndpoint;
import io.nop.actuator.endpoint.NopActuatorCapabilitiesEndpoint;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.biz.BizMutation;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.annotations.data.DataBean;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLFieldDefinition;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cross-endpoint P0 contract: all eight operations exist and answer once, every result carries meta and its
 * top-level keys, every return type is a top-level NopActuator @DataBean, and the BizModel exposes queries
 * only. Per-endpoint empty/invalid matrices are owned by the individual TestActuator&lt;Endpoint&gt;Endpoint
 * classes; capabilities is N/A there because it has no parameters and always has data when enabled.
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
@NopTestProperty(name = "nop.actuator.endpoint.vfs.enabled", value = "true")
public class TestActuatorEndpointsP0 extends JunitBaseTestCase {
    @Inject
    IGraphQLEngine graphQLEngine;

    private final AtomicInteger userSeq = new AtomicInteger();

    static Stream<Arguments> endpoints() {
        return Stream.of(
                Arguments.of("capabilities", Map.of(),
                        List.of("module", "endpoints", "limits", "features", "auth", "vfs", "debugMode")),
                Arguments.of("models", Map.of(), List.of("mode", "registry")),
                Arguments.of("model", Map.of("path", "/nop/actuator/app.module.yaml"),
                        List.of("path", "exists", "resolvedPath", "layer", "fileType", "size", "lastModified",
                                "tracked")),
                Arguments.of("beans", Map.of(), List.of("view", "total", "beans")),
                Arguments.of("config", Map.of("prefix", "nop.actuator"), List.of("total", "entries")),
                Arguments.of("graphqlSchema", Map.of(),
                        List.of("defaultsOmitted", "operationCounts", "typeCount", "content")),
                Arguments.of("graphqlOperations", Map.of("limit", 1), List.of("total", "operations")),
                Arguments.of("vfs", Map.of("path", "/nop/actuator"),
                        List.of("path", "exists", "directory", "resolvedPath", "layer", "children")));
    }

    @ParameterizedTest
    @MethodSource("endpoints")
    public void testOperationAnswersWithContractKeys(String endpointId, Map<String, Object> args,
                                                     List<String> topLevelKeys) {
        Map<String, GraphQLFieldDefinition> operations = graphQLEngine.getSchemaLoader()
                .getBizOperationDefinitions("NopActuator");
        assertNotNull(operations);
        assertTrue(operations.containsKey(endpointId), "operation must exist: " + endpointId);

        Map<String, Object> data = data(execute(endpointId, args));
        Map<String, Object> meta = map(data.get("meta"));
        assertEquals(endpointId, meta.get("endpoint"));
        for (String key : topLevelKeys) {
            assertTrue(data.containsKey(key), endpointId + " is missing top-level key " + key);
            assertNotNull(data.get(key), endpointId + "." + key + " must not be null in the default view");
        }
    }

    @Test
    public void testCapabilitiesEmptyAndInvalidMatrixIsNotApplicable() throws Exception {
        Method method = NopActuatorCapabilitiesEndpoint.class.getMethod("capabilities",
                io.nop.core.context.IServiceContext.class);
        assertEquals(1, method.getParameterCount(),
                "capabilities takes no request parameter: no empty-data or illegal-argument shape exists");
    }

    @Test
    public void testReturnTypesAreTopLevelDataBeans() {
        for (IActuatorEndpoint endpoint : BeanContainer.instance()
                .getBeansOfType(IActuatorEndpoint.class).values()) {
            for (Method method : endpoint.getClass().getDeclaredMethods()) {
                if (method.getAnnotation(BizQuery.class) == null)
                    continue;
                Class<?> returnType = method.getReturnType();
                assertNotNull(returnType.getAnnotation(DataBean.class),
                        "return type must be a @DataBean: " + returnType.getName());
                assertNull(returnType.getEnclosingClass(),
                        "return type must be top-level: " + returnType.getName());
                assertTrue(returnType.getSimpleName().startsWith("NopActuator"),
                        "return type must use the NopActuator prefix: " + returnType.getName());
                assertFalse(Map.class.isAssignableFrom(returnType) || returnType == Object.class,
                        "return type must not be Map/Object: " + returnType.getName());
            }
        }
    }

    @Test
    public void testOnlyQueriesNoMutations() {
        int queries = 0;
        int mutations = 0;
        for (IActuatorEndpoint endpoint : BeanContainer.instance()
                .getBeansOfType(IActuatorEndpoint.class).values()) {
            for (Method method : endpoint.getClass().getDeclaredMethods()) {
                if (method.getAnnotation(BizQuery.class) != null)
                    queries++;
                if (method.getAnnotation(BizMutation.class) != null)
                    mutations++;
            }
        }
        assertEquals(8, queries);
        assertEquals(0, mutations);

        List<GraphQLFieldDefinition> mutationOps = graphQLEngine.getSchemaLoader()
                .getOperationDefinitions(GraphQLOperationType.mutation);
        assertTrue(mutationOps.stream().noneMatch(def -> def.getName().startsWith("NopActuator")),
                "NopActuator must have an empty mutation operation set");
    }

    private TestUserContext admin() {
        return new TestUserContext("p0-admin-" + userSeq.incrementAndGet(), "admin");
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

    private ApiResponse<?> execute(String endpointId, Map<String, Object> args) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(new LinkedHashMap<>(args));
        IGraphQLExecutionContext context = graphQLEngine.newRpcContext(GraphQLOperationType.query,
                "NopActuator__" + endpointId, request);
        context.getServiceContext().setUserContext(admin());
        return graphQLEngine.executeRpc(context);
    }
}
