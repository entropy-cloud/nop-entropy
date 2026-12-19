/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.auth.IUserContext;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.module.ModuleManager;
import io.nop.core.module.ModuleModel;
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
 * L1 only: the module is on the classpath and discovered, but neither the runtime bean nor any endpoint
 * exists by default.
 */
@NopTestConfig(testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
public class TestActuatorGatingDefaultOff extends JunitBaseTestCase {
    @Inject
    IGraphQLEngine graphQLEngine;

    @Test
    public void testDefaultConfigurationExposesNothing() {
        ModuleModel module = ModuleManager.instance().getEnabledModuleMap(false).get("nop-actuator");
        assertNotNull(module, "L1: nop-actuator module must be discovered");
        assertEquals("2.0", module.getVersion());

        assertFalse(BeanContainer.instance().containsBean("nopActuatorRuntime"),
                "L2: runtime bean must be absent when nop.actuator.enabled is missing");
        assertFalse(graphQLEngine.getSchemaLoader().getBizObjNames().contains("NopActuator"),
                "no NopActuator BizObject may exist by default");
        String errorCode = errorCodeOf("capabilities", Map.of(), null);
        assertNotNull(errorCode, "calling a gated-off operation must fail");
        assertTrue(errorCode.startsWith("nop.err.biz.") || errorCode.startsWith("nop.err.graphql."),
                "must be a platform unknown-operation error, was: " + errorCode);
        assertFalse(errorCode.startsWith("nop.err.actuator."),
                "a gated-off endpoint must not reach actuator code: " + errorCode);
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
