/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.endpoint;

import io.nop.actuator.collect.ActuatorGraphQLCollector;
import io.nop.actuator.model.NopActuatorSchemaTextResult;
import io.nop.actuator.support.ActuatorRuntime;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.Name;
import io.nop.api.core.annotations.core.Optional;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.core.context.IServiceContext;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;

import static io.nop.actuator.ActuatorConstants.BIZ_MODEL_NAME;

/**
 * GraphQL schema endpoint (design §7.6): the merged SDL with parameter default values removed, without
 * touching the shared schema document or the global introspection switch.
 */
@BizModel(BIZ_MODEL_NAME)
public class NopActuatorGraphQLSchemaEndpoint extends AbstractNopActuatorEndpoint {
    @Inject
    protected IGraphQLEngine graphQLEngine;

    private final ActuatorGraphQLCollector collector = new ActuatorGraphQLCollector();

    public NopActuatorGraphQLSchemaEndpoint(ActuatorRuntime runtime) {
        super(runtime, "graphqlSchema");
    }

    @BizQuery
    @Auth(roles = "admin,nop-admin")
    public NopActuatorSchemaTextResult graphqlSchema(@Name("maxBytes") @Optional Integer maxBytes,
                                                     IServiceContext context) {
        return execute(context, maxBytes, (budget, meta) ->
                collector.collectSchema(budget, meta, graphQLEngine.getSchemaLoader()));
    }
}
