/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.endpoint.AbstractNopActuatorEndpoint;
import io.nop.actuator.support.ActuatorRuntime;
import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.auth.IUserContext;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.context.IServiceContext;
import io.nop.core.context.ServiceContextImpl;
import io.nop.core.unittest.BaseTestCase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Keeps the evidence the removed probes provided: {@code AbstractNopActuatorEndpoint.execute} runs the guard
 * and the rate limit before the endpoint body, and a rejection never executes the body. This is a plain
 * JUnit test subclass, not a bean and not a {@code @BizModel}.
 */
public class TestActuatorEndpointPipeline {
    private static final String PERMITS = "nop.actuator.rate-limit.permits-per-second";

    private final ActuatorRuntime runtime = new ActuatorRuntime();

    private final ProbeEndpoint endpoint = new ProbeEndpoint(runtime);

    private final IActionAuthChecker checker = (permission, context) -> true;

    @AfterEach
    public void tearDown() {
        BaseTestCase.clearTestConfig(PERMITS);
        IUserContext.set(null);
    }

    @Test
    public void testGuardRejectionSkipsBody() {
        ServiceContextImpl context = context(new TestUserContext("pipeline-user", "user"));

        NopException e = assertThrows(NopException.class, () -> endpoint.call(context));
        assertEquals("nop.err.actuator.permission-denied", e.getErrorCode());
        assertEquals(0, endpoint.calls.get());
    }

    @Test
    public void testNoUserSkipsBody() {
        IUserContext.set(null);
        ServiceContextImpl context = new ServiceContextImpl();
        context.setActionAuthChecker(checker);

        NopException e = assertThrows(NopException.class, () -> endpoint.call(context));
        assertEquals("nop.err.actuator.no-auth", e.getErrorCode());
        assertEquals(0, endpoint.calls.get());
    }

    @Test
    public void testRateLimitRejectionSkipsBody() {
        BaseTestCase.setTestConfig(PERMITS, 1);
        ServiceContextImpl context = context(new TestUserContext("pipeline-rate", "admin"));

        endpoint.call(context);
        assertEquals(1, endpoint.calls.get());

        NopException e = assertThrows(NopException.class, () -> endpoint.call(context));
        assertEquals("nop.err.actuator.rate-limited", e.getErrorCode());
        assertEquals(1, endpoint.calls.get(), "the body must not run when the rate limit rejects");
    }

    @Test
    public void testSuccessRunsBody() {
        Object result = endpoint.call(context(new TestUserContext("pipeline-ok", "admin")));
        assertEquals(1, endpoint.calls.get());
        assertEquals("pipelineProbe", ((io.nop.actuator.model.NopActuatorResultMeta) result).getEndpoint());
    }

    private ServiceContextImpl context(IUserContext user) {
        ServiceContextImpl context = new ServiceContextImpl();
        context.setUserContext(user);
        context.setActionAuthChecker(checker);
        return context;
    }

    static class ProbeEndpoint extends AbstractNopActuatorEndpoint {
        final AtomicInteger calls = new AtomicInteger();

        ProbeEndpoint(ActuatorRuntime runtime) {
            super(runtime, "pipelineProbe");
        }

        Object call(IServiceContext context) {
            return execute(context, null, (budget, meta) -> {
                calls.incrementAndGet();
                return meta;
            });
        }
    }
}
