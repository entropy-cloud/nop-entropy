/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.endpoint.TestProbeAEndpoint;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * With {@code nop.auth.enable-action-auth=true} the platform @Auth check runs before the method, so a
 * non-admin gets a platform error instead of the actuator guard error; the guard still runs for admins.
 */
@NopTestConfig(enableActionAuth = OptionalBoolean.TRUE,
        testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
@NopTestProperty(name = "nop.actuator.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.test-probe-a.enabled", value = "true")
public class TestActuatorAccessGuardAuthEnabled extends JunitBaseTestCase {
    @Inject
    IGraphQLEngine graphQLEngine;

    @Inject
    TestProbeAEndpoint probeA;

    @Test
    public void testAdminCallSucceeds() {
        assertEquals(0, execute("testProbeA", new TestUserContext("auth-admin", "admin")).getStatus());
    }

    @Test
    public void testNonAdminGetsPlatformAuthErrorFirst() {
        probeA.resetCallCount();

        String errorCode = errorCodeOf("testProbeA", new TestUserContext("auth-user", "user"));
        assertNotNull(errorCode, "non-admin must be rejected");
        assertTrue(errorCode.startsWith("nop.err.auth.") || errorCode.startsWith("nop.err.graphql."),
                "platform @Auth error must come first, was: " + errorCode);
        assertFalse(errorCode.startsWith("nop.err.actuator."),
                "actuator guard must not be reached when the platform rejects, was: " + errorCode);
        assertEquals(0, probeA.getCallCount(), "endpoint body must not run");
    }

    private String errorCodeOf(String action, TestUserContext user) {
        try {
            ApiResponse<?> response = execute(action, user);
            return response.getStatus() == 0 ? null : response.getCode();
        } catch (NopException e) {
            return e.getErrorCode();
        }
    }

    private ApiResponse<?> execute(String action, TestUserContext user) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(Map.of());
        IGraphQLExecutionContext context = graphQLEngine.newRpcContext(GraphQLOperationType.query,
                "NopActuator__" + action, request);
        context.getServiceContext().setUserContext(user);
        return graphQLEngine.executeRpc(context);
    }
}
