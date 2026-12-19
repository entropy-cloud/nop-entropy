/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.endpoint;

import io.nop.actuator.collect.ActuatorModelCollector;
import io.nop.actuator.model.NopActuatorModelDetailResult;
import io.nop.actuator.support.ActuatorRuntime;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.Name;
import io.nop.api.core.annotations.core.Optional;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.context.IServiceContext;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.core.resource.VirtualFileSystem;

import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_MODEL_BYTES;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MODEL_CONTENT_ENABLED;
import static io.nop.actuator.ActuatorConstants.BIZ_MODEL_NAME;
import static io.nop.actuator.NopActuatorErrors.ARG_DETAIL;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_INVALID_ARGUMENT;

/**
 * Model detail endpoint (design §7.3): metadata of one model resource and, when the content sub-capability
 * is enabled, a bounded redacted content view. Parameters pass through the single normalization entry.
 */
@BizModel(BIZ_MODEL_NAME)
public class NopActuatorModelEndpoint extends AbstractNopActuatorEndpoint {
    private final ActuatorModelCollector collector = new ActuatorModelCollector();

    public NopActuatorModelEndpoint(ActuatorRuntime runtime) {
        super(runtime, "model");
    }

    @BizQuery
    @Auth(roles = "admin,nop-admin")
    public NopActuatorModelDetailResult model(@Name("path") String path,
                                              @Name("view") @Optional String view,
                                              @Name("maxBytes") @Optional Integer maxBytes,
                                              IServiceContext context) {
        return execute(context, maxBytes, (budget, meta) ->
                collector.collectDetail(budget, meta, ResourceComponentManager.instance(),
                        VirtualFileSystem.instance(), normalizePath(path), normalizeView(view),
                        CFG_ACTUATOR_MODEL_CONTENT_ENABLED.get(), runtime.getRedactor(),
                        CFG_ACTUATOR_MAX_MODEL_BYTES.get()));
    }

    /**
     * Single parameter normalization entry for the path: required, trimmed and non-empty.
     */
    public static String normalizePath(String path) {
        String trimmed = path == null ? null : path.trim();
        if (trimmed == null || trimmed.isEmpty())
            throw new NopException(ERR_ACTUATOR_INVALID_ARGUMENT).param(ARG_DETAIL, "path is required");
        return trimmed;
    }

    /**
     * Single parameter normalization entry for the view: absent means meta, unknown values are rejected
     * instead of silently degrading to meta.
     */
    public static String normalizeView(String view) {
        String trimmed = view == null ? null : view.trim();
        if (trimmed == null || trimmed.isEmpty())
            return ActuatorModelCollector.VIEW_META;
        if (ActuatorModelCollector.VIEW_META.equals(trimmed) || ActuatorModelCollector.VIEW_JSON.equals(trimmed)
                || ActuatorModelCollector.VIEW_XML.equals(trimmed) || ActuatorModelCollector.VIEW_TEXT.equals(trimmed))
            return trimmed;
        throw new NopException(ERR_ACTUATOR_INVALID_ARGUMENT).param(ARG_DETAIL, "unknown view: " + trimmed);
    }
}
