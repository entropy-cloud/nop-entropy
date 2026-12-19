/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.endpoint;

import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.actuator.support.ActuatorRuntime;
import io.nop.actuator.support.OutputBudget;
import io.nop.api.core.auth.IUserContext;
import io.nop.core.context.IServiceContext;

/**
 * Shared endpoint base. It owns the mandatory request pipeline - administrator guard, then per-user rate
 * limit, then budget creation - and only then invokes the endpoint body. It deliberately offers no default
 * body returning an empty value or list.
 */
public abstract class AbstractNopActuatorEndpoint implements IActuatorEndpoint {
    protected final ActuatorRuntime runtime;

    private final String endpointId;

    protected AbstractNopActuatorEndpoint(ActuatorRuntime runtime, String endpointId) {
        this.runtime = runtime;
        this.endpointId = endpointId;
    }

    @Override
    public String getEndpointId() {
        return endpointId;
    }

    /**
     * Runs the pipeline around the endpoint body. Any guard or rate-limit failure propagates and the body is
     * never executed.
     */
    protected <T> T execute(IServiceContext context, Integer maxBytes, EndpointBody<T> body) {
        IUserContext user = runtime.getAccessGuard().requireAdmin(context);
        runtime.getRateLimiter().acquire(user.getUserId(), endpointId);

        OutputBudget budget = runtime.newBudget(maxBytes);
        NopActuatorResultMeta meta = runtime.newMeta(endpointId);
        T result = body.apply(budget, meta);
        runtime.markTruncated(meta, budget);
        return result;
    }

    @FunctionalInterface
    public interface EndpointBody<T> {
        T apply(OutputBudget budget, NopActuatorResultMeta meta);
    }
}
