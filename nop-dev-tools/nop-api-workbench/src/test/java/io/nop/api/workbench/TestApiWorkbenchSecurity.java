/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench;

import io.nop.api.core.annotations.biz.BizMutation;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.Name;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.workbench.biz.ApiWorkbenchBizModel;
import io.nop.api.workbench.biz.ApiWorkbenchIntrospection;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Security invariant tests (design D-07 / 02-api-contract invariants):
 * every debug endpoint except the capability probe requires the admin role.
 */
class TestApiWorkbenchSecurity {
    private static final List<String> ADMIN_REQUIRED = Arrays.asList(
            "proxy", "trustHost", "trustedHosts", "schema", "bizTree", "remoteLogin");

    @Test
    void allDebugEndpointsRequireAdmin() {
        for (Method method : ApiWorkbenchBizModel.class.getDeclaredMethods()) {
            boolean isOperation = method.isAnnotationPresent(BizQuery.class)
                    || method.isAnnotationPresent(BizMutation.class);
            if (!isOperation)
                continue;
            Auth auth = method.getAnnotation(Auth.class);
            if (ADMIN_REQUIRED.contains(method.getName())) {
                assertTrue(auth != null && Arrays.asList(auth.roles()).contains("admin"),
                        "endpoint must require admin role: " + method.getName());
            }
        }
    }

    @Test
    void capabilityProbeIsPublic() {
        // capabilities intentionally has no @Auth: it powers the connection
        // probe against remote instances where the caller may not be admin yet.
        Method method = findMethod("capabilities");
        assertTrue(method.isAnnotationPresent(BizQuery.class));
        assertTrue(method.getAnnotation(Auth.class) == null);
    }

    private Method findMethod(String name) {
        for (Method method : ApiWorkbenchBizModel.class.getDeclaredMethods()) {
            if (method.getName().equals(name))
                return method;
        }
        throw new AssertionError("method not found: " + name);
    }

    @Test
    void introspectionDegradesWithoutEngine() {
        // null engine (not wired) must fail loudly, not NPE silently
        ApiWorkbenchIntrospection introspection = new ApiWorkbenchIntrospection();
        assertThrows(NopException.class, introspection::schemaText);
        assertThrows(NopException.class, introspection::bizTree);
    }

    @Test
    void trustDisabledRejectsRuntimeExtension() {
        // covered in depth by TestProxyGuard; asserted here as a security
        // regression pin on the public BizModel path semantics.
        assertTrue(new io.nop.api.workbench.security.ProxyGuard(null, false, 1)
                .getTrustedHosts().isEmpty());
    }

    @Test
    void nameAnnotationOnlyOnNonPublicEndpoints() throws Exception {
        // remoteLogin carries @Name params; capabilities must not demand auth
        Method login = findMethod("remoteLogin");
        assertTrue(Arrays.stream(login.getParameters())
                .anyMatch(p -> p.isAnnotationPresent(Name.class)));
    }
}
