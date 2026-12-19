/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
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
 * L2 + one L3 switch: exactly endpoint A appears and is callable, endpoint B stays absent.
 */
@NopTestConfig(testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
@NopTestProperty(name = "nop.actuator.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.capabilities.enabled", value = "true")
public class TestActuatorGatingSingleEndpoint extends JunitBaseTestCase {
    @Inject
    IGraphQLEngine graphQLEngine;

    @Test
    public void testOnlyEnabledEndpointAppears() {
        Map<String, ?> operations = graphQLEngine.getSchemaLoader().getBizOperationDefinitions("NopActuator");
        assertNotNull(operations);
        assertTrue(operations.containsKey("capabilities"),
                "enabled endpoint must be exposed: " + operations.keySet());
        assertFalse(operations.containsKey("models"), "disabled endpoint must not be exposed");

        ApiResponse<?> response = execute("capabilities", Map.of(), new TestUserContext("admin-single", "admin"));
        assertEquals(0, response.getStatus(), "enabled endpoint must succeed: " + response);

        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) response.getData();
        @SuppressWarnings("unchecked")
        Map<String, Object> meta = (Map<String, Object>) data.get("meta");
        assertEquals("capabilities", meta.get("endpoint"));
    }

    private ApiResponse<?> execute(String action, Map<String, Object> args, TestUserContext user) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(args);
        IGraphQLExecutionContext context = graphQLEngine.newRpcContext(GraphQLOperationType.query,
                "NopActuator__" + action, request);
        context.getServiceContext().setUserContext(user);
        return graphQLEngine.executeRpc(context);
    }
}
