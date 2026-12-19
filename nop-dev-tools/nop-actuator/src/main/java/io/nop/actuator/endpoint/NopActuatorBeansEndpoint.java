/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.endpoint;

import io.nop.actuator.collect.ActuatorBeanCollector;
import io.nop.actuator.model.NopActuatorBeanListResult;
import io.nop.actuator.support.ActuatorCursor;
import io.nop.actuator.support.ActuatorRuntime;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.Name;
import io.nop.api.core.annotations.core.Optional;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.api.core.ioc.IBeanContainer;
import io.nop.core.context.IServiceContext;

import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_BEANS_XML_ENABLED;
import static io.nop.actuator.ActuatorConstants.BIZ_MODEL_NAME;
import static io.nop.actuator.NopActuatorErrors.ARG_DETAIL;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_INVALID_ARGUMENT;

/**
 * Beans endpoint (design §7.4): the enabled IoC bean inventory as summaries, or the merged bean XML behind
 * the {@code beans.xml-enabled} sub-capability. Parameters pass through the single normalization entry.
 */
@BizModel(BIZ_MODEL_NAME)
public class NopActuatorBeansEndpoint extends AbstractNopActuatorEndpoint {
    public static final int DEFAULT_LIMIT = 50;

    private final ActuatorBeanCollector collector = new ActuatorBeanCollector();

    public NopActuatorBeansEndpoint(ActuatorRuntime runtime) {
        super(runtime, "beans");
    }

    @BizQuery
    @Auth(roles = "admin,nop-admin")
    public NopActuatorBeanListResult beans(@Name("view") @Optional String view,
                                           @Name("limit") @Optional Integer limit,
                                           @Name("cursor") @Optional String cursor,
                                           @Name("maxBytes") @Optional Integer maxBytes,
                                           IServiceContext context) {
        String normalizedView = normalizeView(view);
        boolean xml = ActuatorBeanCollector.VIEW_XML.equals(normalizedView);
        return execute(context, xml ? maxBytes : null, (budget, meta) -> {
            IBeanContainer container = BeanContainer.isInitialized() ? BeanContainer.instance() : null;
            if (xml) {
                return collector.collectXml(budget, meta, container,
                        CFG_ACTUATOR_BEANS_XML_ENABLED.get(), runtime.getRedactor());
            }

            int effectiveLimit = runtime.clampLimit(limit == null ? DEFAULT_LIMIT : limit,
                    Integer.MAX_VALUE, meta);
            String after = cursor == null ? null : ActuatorCursor.decode(cursor, getEndpointId(),
                    ActuatorBeanCollector.scope(ActuatorBeanCollector.VIEW_SUMMARY));
            return collector.collectSummary(budget, meta, container, effectiveLimit, after);
        });
    }

    /**
     * Single parameter normalization entry: absent means summary, unknown values are rejected.
     */
    public static String normalizeView(String view) {
        String trimmed = view == null ? null : view.trim();
        if (trimmed == null || trimmed.isEmpty())
            return ActuatorBeanCollector.VIEW_SUMMARY;
        if (ActuatorBeanCollector.VIEW_SUMMARY.equals(trimmed) || ActuatorBeanCollector.VIEW_XML.equals(trimmed))
            return trimmed;
        throw new NopException(ERR_ACTUATOR_INVALID_ARGUMENT).param(ARG_DETAIL, "unknown view: " + trimmed);
    }
}
