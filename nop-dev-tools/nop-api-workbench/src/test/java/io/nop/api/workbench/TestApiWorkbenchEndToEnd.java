/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.core.OptionalBoolean;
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

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * E2E over the real IoC container + GraphQL engine (T2a, design 02-api-contract):
 * module discovery, gate-off behaviour, capability probe and the admin
 * authorization path for the debug endpoints.
 */
@NopTestConfig(enableActionAuth = OptionalBoolean.TRUE,
        testBeansFile = "/nop/api-workbench/beans/test-api-workbench.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
@NopTestProperty(name = "nop.api-workbench.enabled", value = "true")
public class TestApiWorkbenchEndToEnd extends JunitBaseTestCase {
    @Inject
    IGraphQLEngine graphQLEngine;

    @Test
    public void testModuleDiscoveredAndBeansAssembled() {
        ModuleModel module = ModuleManager.instance().getEnabledModuleMap(false).get("nop-api-workbench");
        assertNotNull(module, "module must be discovered from _vfs/_module marker");
        assertTrue(BeanContainer.instance().containsBean("nopApiWorkbenchProxyGuard"),
                "gate-on: proxy guard bean must exist");
        assertTrue(BeanContainer.instance().containsBean("nopApiWorkbenchProxy"),
                "gate-on: proxy bean must exist");
        assertTrue(graphQLEngine.getSchemaLoader().getBizObjNames().contains("ApiWorkbench"),
                "gate-on: ApiWorkbench BizObject must be registered");
    }

    @Test
    public void testCapabilitiesProbeIsPublic() {
        // real deployments always carry an (anonymous) user from the auth filter;
        // the probe has no @Auth so any identity may call it, unlike the debug
        // endpoints which require admin.
        IUserContext anon = new TestUserContext("anonymous");
        ApiResponse<?> response = execute("capabilities", Map.of(), anon);
        assertEquals(0, response.getStatus(), "capability probe must work for anonymous user");
    }

    @Test
    public void testAdminCanCallDebugEndpoints() {
        ApiResponse<?> schemaResponse = execute("schema", Map.of(), admin());
        assertEquals(0, schemaResponse.getStatus(), "admin must pass @Auth on schema");
        Map<?, ?> data = (Map<?, ?>) schemaResponse.getData();
        assertTrue(data != null && data.get("sdl") != null && !String.valueOf(data.get("sdl")).isEmpty(),
                "schema endpoint must return merged SDL");

        ApiResponse<?> treeResponse = execute("bizTree", Map.of(), admin());
        assertEquals(0, treeResponse.getStatus(), "admin must pass @Auth on bizTree");
        assertTrue(treeResponse.getData() instanceof List<?>);
    }

    @Test
    public void testAnonymousDebugCallIsRejected() {
        String code = errorCodeOf("schema", null);
        assertNotNull(code, "anonymous schema call must be rejected");
        assertTrue(code.startsWith("nop.err.auth.") || code.startsWith("nop.err.graphql."),
                "must be a platform auth error, was: " + code);
        assertFalse(code.startsWith("nop.err.api-workbench."),
                "must not reach workbench code without auth");

        String proxyCode = errorCodeOf("proxy", null);
        assertNotNull(proxyCode, "anonymous proxy call must be rejected");
        assertFalse(proxyCode.startsWith("nop.err.api-workbench."),
                "proxy must not run without auth");
    }

    @Test
    public void testSchemaSdlDescribesThisApplication() {
        ApiResponse<?> response = execute("schema", Map.of(), admin());
        Map<?, ?> data = (Map<?, ?>) response.getData();
        String sdl = String.valueOf(data.get("sdl"));
        assertTrue(sdl.contains("ApiWorkbench"), "SDL must contain the workbench's own BizObject");
        assertTrue(sdl.contains("capabilities"), "SDL must contain the capabilities query");
    }

    private IUserContext admin() {
        return new TestUserContext("admin-user", "admin");
    }

    private String errorCodeOf(String action, IUserContext user) {
        try {
            ApiResponse<?> response = execute(action, Map.of(), user);
            return response.getStatus() == 0 ? null : response.getCode();
        } catch (NopException e) {
            return e.getErrorCode();
        }
    }

    private ApiResponse<?> execute(String action, Map<String, Object> args, IUserContext user) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(args);
        GraphQLOperationType opType = action.equals("proxy") || action.equals("trustHost")
                || action.equals("remoteLogin")
                ? GraphQLOperationType.mutation : GraphQLOperationType.query;
        IGraphQLExecutionContext context = graphQLEngine.newRpcContext(opType,
                "ApiWorkbench__" + action, request);
        if (user != null)
            context.getServiceContext().setUserContext(user);
        return graphQLEngine.executeRpc(context);
    }
}
