/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.security.ActuatorAccessGuard;
import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.auth.IUserContext;
import io.nop.api.core.context.BaseContextProvider;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.api.core.ioc.IBeanContainer;
import io.nop.auth.core.login.UserContextImpl;
import io.nop.core.context.ServiceContextImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Fail-closed guard matrix (design §5.2): no user, no checker, non-admin, admin, nop-admin, context checker
 * priority and container fallback.
 */
public class TestActuatorAccessGuard {
    private final ActuatorAccessGuard guard = new ActuatorAccessGuard();

    private final IActionAuthChecker checker = (permission, context) -> true;

    @AfterEach
    public void clearGlobalState() {
        BeanContainer.registerInstance(null);
        BaseContextProvider.clear();
    }

    @Test
    public void testNoUserRejected() {
        ServiceContextImpl context = new ServiceContextImpl();

        NopException e = assertThrows(NopException.class, () -> guard.requireAdmin(context));
        assertEquals("nop.err.actuator.no-auth", e.getErrorCode());
    }

    @Test
    public void testAdminWithoutCheckerRejected() {
        ServiceContextImpl context = new ServiceContextImpl();
        context.setUserContext(user("admin"));

        NopException e = assertThrows(NopException.class, () -> guard.requireAdmin(context));
        assertEquals("nop.err.actuator.no-auth-checker", e.getErrorCode());
    }

    @Test
    public void testNonAdminRejected() {
        ServiceContextImpl context = new ServiceContextImpl();
        context.setUserContext(user("user"));
        context.setActionAuthChecker(checker);

        NopException e = assertThrows(NopException.class, () -> guard.requireAdmin(context));
        assertEquals("nop.err.actuator.permission-denied", e.getErrorCode());
    }

    @Test
    public void testAdminPasses() {
        ServiceContextImpl context = new ServiceContextImpl();
        IUserContext user = user("admin");
        context.setUserContext(user);
        context.setActionAuthChecker(checker);

        assertSame(user, guard.requireAdmin(context));
    }

    @Test
    public void testNopAdminPasses() {
        ServiceContextImpl context = new ServiceContextImpl();
        IUserContext user = user("nop-admin");
        context.setUserContext(user);
        context.setActionAuthChecker(checker);

        assertSame(user, guard.requireAdmin(context));
    }

    @Test
    public void testUserContextFallbackToGlobal() {
        IUserContext user = user("admin");
        IUserContext.set(user);
        ServiceContextImpl context = new ServiceContextImpl();
        context.setActionAuthChecker(checker);

        assertSame(user, guard.requireAdmin(context));
    }

    @Test
    public void testContextCheckerTakesPriorityOverContainer() {
        BeanContainer.registerInstance(container(proxy -> {
            throw new AssertionError("container must not be consulted when the context has a checker");
        }));

        ServiceContextImpl context = new ServiceContextImpl();
        IUserContext user = user("admin");
        context.setUserContext(user);
        context.setActionAuthChecker(checker);

        assertSame(user, guard.requireAdmin(context));
    }

    @Test
    public void testContainerFallbackForChecker() {
        BeanContainer.registerInstance(container(proxy -> checker));

        ServiceContextImpl context = new ServiceContextImpl();
        IUserContext user = user("admin");
        context.setUserContext(user);

        assertSame(user, guard.requireAdmin(context));
    }

    @Test
    public void testNoContainerFallbackWhenContainerNotInitialized() {
        ServiceContextImpl context = new ServiceContextImpl();
        context.setUserContext(user("admin"));

        NopException e = assertThrows(NopException.class, () -> guard.requireAdmin(context));
        assertEquals("nop.err.actuator.no-auth-checker", e.getErrorCode());
    }

    private IUserContext user(String... roles) {
        UserContextImpl user = new UserContextImpl();
        user.setUserId("u1");
        Set<String> roleSet = new LinkedHashSet<>();
        for (String role : roles) {
            roleSet.add(role);
        }
        user.setRoles(roleSet);
        return user;
    }

    private IBeanContainer container(java.util.function.Function<Object, Object> tryGetBeanByType) {
        return (IBeanContainer) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class[]{IBeanContainer.class}, (proxy, method, args) -> {
                    if ("tryGetBeanByType".equals(method.getName()))
                        return tryGetBeanByType.apply(args[0]);
                    throw new UnsupportedOperationException("unexpected container call: " + method.getName());
                });
    }
}
