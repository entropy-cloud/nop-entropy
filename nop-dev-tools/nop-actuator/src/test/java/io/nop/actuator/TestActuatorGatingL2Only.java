/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * L2 on, L3 off: the runtime bean exists but no endpoint operation appears.
 */
@NopTestConfig(testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
@NopTestProperty(name = "nop.actuator.enabled", value = "true")
public class TestActuatorGatingL2Only extends JunitBaseTestCase {
    @Inject
    IGraphQLEngine graphQLEngine;

    @Test
    public void testRuntimeBeanOnly() {
        assertTrue(BeanContainer.instance().containsBean("nopActuatorRuntime"),
                "L2: runtime bean must exist when nop.actuator.enabled=true");
        assertFalse(graphQLEngine.getSchemaLoader().getBizObjNames().contains("NopActuator"),
                "L3: no endpoint is enabled, so NopActuator must not exist");

        String errorCode = errorCodeOf("capabilities");
        assertNotNull(errorCode, "gated-off probe must fail");
        assertFalse(errorCode.startsWith("nop.err.actuator."), "must fail before actuator code: " + errorCode);
    }

    private String errorCodeOf(String action) {
        try {
            ApiRequest<Map<String, Object>> request = new ApiRequest<>();
            request.setData(Map.of());
            IGraphQLExecutionContext context = graphQLEngine.newRpcContext(GraphQLOperationType.query,
                    "NopActuator__" + action, request);
            ApiResponse<?> response = graphQLEngine.executeRpc(context);
            return response.getStatus() == 0 ? null : response.getCode();
        } catch (NopException e) {
            return e.getErrorCode();
        }
    }
}
