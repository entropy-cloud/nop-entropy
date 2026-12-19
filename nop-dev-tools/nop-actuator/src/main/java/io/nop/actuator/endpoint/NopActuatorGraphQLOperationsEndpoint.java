/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.endpoint;

import io.nop.actuator.collect.ActuatorGraphQLCollector;
import io.nop.actuator.model.NopActuatorOperationListResult;
import io.nop.actuator.support.ActuatorCursor;
import io.nop.actuator.support.ActuatorRuntime;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.Name;
import io.nop.api.core.annotations.core.Optional;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.context.IServiceContext;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;

import static io.nop.actuator.ActuatorConstants.BIZ_MODEL_NAME;
import static io.nop.actuator.NopActuatorErrors.ARG_DETAIL;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_INVALID_ARGUMENT;

/**
 * GraphQL operations endpoint (design §7.7): structured operation inventory with args and auth metadata.
 * Parameters pass through the single normalization entry.
 */
@BizModel(BIZ_MODEL_NAME)
public class NopActuatorGraphQLOperationsEndpoint extends AbstractNopActuatorEndpoint {
    public static final int DEFAULT_LIMIT = 50;

    @Inject
    protected IGraphQLEngine graphQLEngine;

    private final ActuatorGraphQLCollector collector = new ActuatorGraphQLCollector();

    public NopActuatorGraphQLOperationsEndpoint(ActuatorRuntime runtime) {
        super(runtime, "graphqlOperations");
    }

    @BizQuery
    @Auth(roles = "admin,nop-admin")
    public NopActuatorOperationListResult graphqlOperations(@Name("opType") @Optional String opType,
                                                            @Name("bizObjName") @Optional String bizObjName,
                                                            @Name("limit") @Optional Integer limit,
                                                            @Name("cursor") @Optional String cursor,
                                                            IServiceContext context) {
        String normalizedOpType = normalizeOpType(opType);
        String normalizedBizObjName = trimToNull(bizObjName);
        return execute(context, null, (budget, meta) -> {
            int effectiveLimit = runtime.clampLimit(limit == null ? DEFAULT_LIMIT : limit,
                    Integer.MAX_VALUE, meta);
            String after = cursor == null ? null : ActuatorCursor.decode(cursor, getEndpointId(),
                    ActuatorGraphQLCollector.scope(normalizedOpType, normalizedBizObjName));
            return collector.collectOperations(budget, meta, graphQLEngine.getSchemaLoader(),
                    normalizedOpType, normalizedBizObjName, effectiveLimit, after);
        });
    }

    /**
     * Single parameter normalization entry: absent or blank means all types; unknown values are rejected.
     */
    public static String normalizeOpType(String opType) {
        String trimmed = trimToNull(opType);
        if (trimmed == null)
            return null;
        if ("query".equals(trimmed) || "mutation".equals(trimmed) || "subscription".equals(trimmed))
            return trimmed;
        throw new NopException(ERR_ACTUATOR_INVALID_ARGUMENT).param(ARG_DETAIL, "unknown opType: " + trimmed);
    }

    private static String trimToNull(String value) {
        String trimmed = value == null ? null : value.trim();
        return trimmed == null || trimmed.isEmpty() ? null : trimmed;
    }
}
