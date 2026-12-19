/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.endpoint.TestProbeAEndpoint;
import io.nop.actuator.model.NopActuatorLayerRef;
import io.nop.actuator.support.ActuatorPathHelper;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.auth.IUserContext;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.time.CoreMetrics;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.commons.test.time.ManualClock;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.impl.InMemoryTextResource;
import io.nop.core.resource.store.InMemoryResourceStore;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLFieldDefinition;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Full matrix with both probes enabled: operation sets, result metadata, no mutations, debug independence,
 * public-path non-implication, guard rejections on the real GraphQL entry, rate limiting, budget behavior and
 * the VFS base/in-memory classification branches.
 */
@NopTestConfig(enableActionAuth = OptionalBoolean.FALSE,
        testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
@NopTestProperty(name = "nop.actuator.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.test-probe-a.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.test-probe-b.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.rate-limit.permits-per-second", value = "1")
public class TestActuatorGating extends JunitBaseTestCase {
    @Inject
    IGraphQLEngine graphQLEngine;

    @Inject
    TestProbeAEndpoint probeA;

    private final ManualClock clock = new ManualClock(1760000000000L);

    @BeforeEach
    public void registerClock() {
        CoreMetrics.registerClock(clock);
    }

    @AfterEach
    public void restoreClock() {
        CoreMetrics.registerClock(CoreMetrics.defaultClock());
    }

    @Test
    public void testBothOperationsExist() {
        Map<String, GraphQLFieldDefinition> operations = graphQLEngine.getSchemaLoader()
                .getBizOperationDefinitions("NopActuator");
        assertTrue(operations.containsKey("testProbeA"));
        assertTrue(operations.containsKey("testProbeB"));
    }

    @Test
    public void testSuccessfulCallMeta() {
        ApiResponse<?> response = execute("testProbeA", Map.of(), new TestUserContext("admin-meta", "admin"));
        Map<String, Object> meta = meta(response);

        assertEquals("testProbeA", meta.get("endpoint"));
        assertEquals(clock.peekMillis(), ((Number) meta.get("generatedAt")).longValue());
        assertEquals(List.of(), meta.get("warnings"));
        assertEquals(0, meta.get("redactedCount"));
        assertEquals(false, meta.get("truncated"));
    }

    @Test
    public void testNoMutationOperations() {
        List<GraphQLFieldDefinition> mutations = graphQLEngine.getSchemaLoader()
                .getOperationDefinitions(GraphQLOperationType.mutation);
        assertTrue(mutations.stream().noneMatch(def -> def.getName().startsWith("NopActuator")),
                "actuator must expose no mutation operation");
    }

    @Test
    public void testCallableWhenDebugUnset() {
        assertFalse(AppConfig.isDebugMode(), "nop.debug must not be set for this test");
        assertEquals(0, execute("testProbeA", Map.of(), new TestUserContext("admin-nodebug", "admin")).getStatus());
    }

    @Test
    public void testServicePublicNotImplicitlySet() {
        Object value = AppConfig.var("nop.auth.service-public");
        assertTrue(value == null || "".equals(value) || Boolean.FALSE.equals(value) || "false".equals(value),
                "actuator must not imply nop.auth.service-public, was: " + value);
    }

    @Test
    public void testAdminCallSucceedsThroughGuard() {
        assertEquals(0, execute("testProbeA", Map.of(), new TestUserContext("admin-guard", "admin")).getStatus());
        assertEquals(0, execute("testProbeB", Map.of(), new TestUserContext("nop-admin-guard", "nop-admin")).getStatus());
    }

    @Test
    public void testNonAdminRejectedByGuardAndBodyNotExecuted() {
        probeA.resetCallCount();
        String errorCode = errorCodeOf("testProbeA", Map.of(), new TestUserContext("plain-user", "user"));
        assertEquals("nop.err.actuator.permission-denied", errorCode);
        assertEquals(0, probeA.getCallCount(), "endpoint body must not run when the guard rejects");
    }

    @Test
    public void testNoUserRejectedByGuard() {
        IUserContext.set(null);
        probeA.resetCallCount();
        String errorCode = errorCodeOf("testProbeA", Map.of(), null);
        assertEquals("nop.err.actuator.no-auth", errorCode);
        assertEquals(0, probeA.getCallCount(), "endpoint body must not run when there is no user");
    }

    @Test
    public void testRateLimitPerUser() {
        TestUserContext user = new TestUserContext("rate-user", "admin");
        assertEquals(0, execute("testProbeA", Map.of(), user).getStatus());
        assertEquals("nop.err.actuator.rate-limited", errorCodeOf("testProbeA", Map.of(), user));
    }

    @Test
    public void testRateLimitIsolatedByUser() {
        assertEquals(0, execute("testProbeA", Map.of(), new TestUserContext("rate-u1", "admin")).getStatus());
        assertEquals(0, execute("testProbeA", Map.of(), new TestUserContext("rate-u2", "admin")).getStatus());
    }

    @Test
    public void testBudgetTruncation() {
        ApiResponse<?> response = execute("testProbeA", Map.of("maxBytes", 12, "itemCount", 5),
                new TestUserContext("admin-budget", "admin"));
        assertEquals(true, meta(response).get("truncated"));
    }

    @Test
    public void testDefaultBudgetDoesNotTruncateSmallResult() {
        ApiResponse<?> response = execute("testProbeA", Map.of(), new TestUserContext("admin-nobudget", "admin"));
        assertEquals(false, meta(response).get("truncated"));
    }

    @Test
    public void testNonPositiveMaxBytesRejected() {
        assertEquals("nop.err.actuator.invalid-argument",
                errorCodeOf("testProbeA", Map.of("maxBytes", 0), new TestUserContext("admin-badbudget", "admin")));
        assertEquals("nop.err.actuator.invalid-argument",
                errorCodeOf("testProbeA", Map.of("maxBytes", -5), new TestUserContext("admin-badbudget2", "admin")));
    }

    @Test
    public void testClassifyBaseAndInMemoryOnRealVfs() {
        String path = "/nop/actuator/app.module.yaml";

        NopActuatorLayerRef base = ActuatorPathHelper.classify(path);
        assertEquals("base", base.getKind());

        InMemoryResourceStore store = new InMemoryResourceStore();
        store.addResource(new InMemoryTextResource(path, "in-memory-override"));
        VirtualFileSystem.instance().updateInMemoryLayer(store);
        try {
            NopActuatorLayerRef inMemory = ActuatorPathHelper.classify(path);
            assertEquals("in-memory", inMemory.getKind());
        } finally {
            VirtualFileSystem.instance().updateInMemoryLayer(null);
        }
        assertEquals("base", ActuatorPathHelper.classify(path).getKind(),
                "classification must return to base after the in-memory layer is removed");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> meta(ApiResponse<?> response) {
        assertEquals(0, response.getStatus(), "expected success: " + response);
        Map<String, Object> data = (Map<String, Object>) response.getData();
        assertNotNull(data.get("meta"), "result must carry meta");
        return (Map<String, Object>) data.get("meta");
    }

    private String errorCodeOf(String action, Map<String, Object> args, IUserContext user) {
        try {
            ApiResponse<?> response = execute(action, args, user);
            return response.getStatus() == 0 ? null : response.getCode();
        } catch (NopException e) {
            return e.getErrorCode();
        }
    }

    private ApiResponse<?> execute(String action, Map<String, Object> args, IUserContext user) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(args);
        IGraphQLExecutionContext context = graphQLEngine.newRpcContext(GraphQLOperationType.query,
                "NopActuator__" + action, request);
        if (user != null)
            context.getServiceContext().setUserContext(user);
        return graphQLEngine.executeRpc(context);
    }
}
