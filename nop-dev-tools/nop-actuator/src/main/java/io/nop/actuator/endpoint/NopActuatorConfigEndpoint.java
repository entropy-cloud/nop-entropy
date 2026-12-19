/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.endpoint;

import io.nop.actuator.collect.ActuatorConfigCollector;
import io.nop.actuator.model.NopActuatorConfigListResult;
import io.nop.actuator.support.ActuatorCursor;
import io.nop.actuator.support.ActuatorRuntime;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.Name;
import io.nop.api.core.annotations.core.Optional;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.context.IServiceContext;

import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_CONFIG_VALUE_LENGTH;
import static io.nop.actuator.ActuatorConstants.BIZ_MODEL_NAME;
import static io.nop.actuator.NopActuatorErrors.ARG_DETAIL;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_INVALID_ARGUMENT;

/**
 * Config endpoint (design §7.5): configuration variables with redacted values and defaults. Parameters
 * pass through the single normalization entry.
 */
@BizModel(BIZ_MODEL_NAME)
public class NopActuatorConfigEndpoint extends AbstractNopActuatorEndpoint {
    public static final int DEFAULT_LIMIT = 50;

    private final ActuatorConfigCollector collector = new ActuatorConfigCollector();

    public NopActuatorConfigEndpoint(ActuatorRuntime runtime) {
        super(runtime, "config");
    }

    @BizQuery
    @Auth(roles = "admin,nop-admin")
    public NopActuatorConfigListResult config(@Name("name") @Optional String name,
                                              @Name("prefix") @Optional String prefix,
                                              @Name("includeValues") @Optional Boolean includeValues,
                                              @Name("includeStatic") @Optional Boolean includeStatic,
                                              @Name("limit") @Optional Integer limit,
                                              @Name("cursor") @Optional String cursor,
                                              IServiceContext context) {
        String normalizedName = trimToNull(name);
        String normalizedPrefix = trimToNull(prefix);
        if (normalizedName != null && normalizedPrefix != null)
            throw new NopException(ERR_ACTUATOR_INVALID_ARGUMENT)
                    .param(ARG_DETAIL, "name and prefix are mutually exclusive");

        boolean withValues = includeValues == null || includeValues;
        boolean withStatic = includeStatic != null && includeStatic;

        return execute(context, null, (budget, meta) -> {
            int effectiveLimit = runtime.clampLimit(limit == null ? DEFAULT_LIMIT : limit,
                    Integer.MAX_VALUE, meta);
            String after = cursor == null ? null : ActuatorCursor.decode(cursor, getEndpointId(),
                    ActuatorConfigCollector.scope(normalizedName, normalizedPrefix, withValues, withStatic));
            return collector.collect(budget, meta, AppConfig.getConfigProvider(), normalizedName,
                    normalizedPrefix, withValues, withStatic, effectiveLimit, after,
                    CFG_ACTUATOR_MAX_CONFIG_VALUE_LENGTH.get(), runtime.getRedactor());
        });
    }

    static String trimToNull(String value) {
        String trimmed = value == null ? null : value.trim();
        return trimmed == null || trimmed.isEmpty() ? null : trimmed;
    }
}
