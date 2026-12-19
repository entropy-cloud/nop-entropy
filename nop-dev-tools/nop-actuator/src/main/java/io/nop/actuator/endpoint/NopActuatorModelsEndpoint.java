/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.endpoint;

import io.nop.actuator.collect.ActuatorModelCollector;
import io.nop.actuator.model.NopActuatorModelListResult;
import io.nop.actuator.support.ActuatorCursor;
import io.nop.actuator.support.ActuatorPathHelper;
import io.nop.actuator.support.ActuatorRuntime;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.Name;
import io.nop.api.core.annotations.core.Optional;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.core.context.IServiceContext;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.core.resource.VirtualFileSystem;

import java.util.LinkedHashMap;
import java.util.Map;

import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_VFS_DEPTH;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_VFS_ENTRIES;
import static io.nop.actuator.ActuatorConstants.BIZ_MODEL_NAME;

/**
 * Models endpoint (design §7.2): model type registry without a path, VFS model resource inventory with
 * one. All parameters pass through the single normalization entry below.
 */
@BizModel(BIZ_MODEL_NAME)
public class NopActuatorModelsEndpoint extends AbstractNopActuatorEndpoint {
    public static final int DEFAULT_LIMIT = 50;
    public static final int DEFAULT_DEPTH = 1;

    private final ActuatorModelCollector collector = new ActuatorModelCollector();

    public NopActuatorModelsEndpoint(ActuatorRuntime runtime) {
        super(runtime, "models");
    }

    @BizQuery
    @Auth(roles = "admin,nop-admin")
    public NopActuatorModelListResult models(@Name("path") @Optional String path,
                                             @Name("depth") @Optional Integer depth,
                                             @Name("limit") @Optional Integer limit,
                                             @Name("cursor") @Optional String cursor,
                                             IServiceContext context) {
        return execute(context, null, (budget, meta) -> {
            String mode = normalizeMode(path);
            int normalizedDepth = normalizeDepth(depth, CFG_ACTUATOR_MAX_VFS_DEPTH.get());
            int effectiveLimit = runtime.clampLimit(limit == null ? DEFAULT_LIMIT : limit,
                    Integer.MAX_VALUE, meta);
            String normalizedPath = ActuatorModelCollector.MODE_INVENTORY.equals(mode)
                    ? ActuatorPathHelper.normalizeVirtualPath(path.trim()) : null;
            String after = cursor == null ? null : ActuatorCursor.decode(cursor, getEndpointId(),
                    scope(mode, normalizedPath, normalizedDepth));

            if (ActuatorModelCollector.MODE_REGISTRY.equals(mode)) {
                return collector.collectRegistry(budget, meta, ResourceComponentManager.instance(),
                        effectiveLimit, after);
            }
            return collector.collectInventory(budget, meta, ResourceComponentManager.instance(),
                    VirtualFileSystem.instance(), normalizedPath, normalizedDepth, effectiveLimit, after,
                    CFG_ACTUATOR_MAX_VFS_ENTRIES.get());
        });
    }

    /**
     * Single parameter normalization entry: an absent or blank path selects the registry mode.
     */
    public static String normalizeMode(String path) {
        String trimmed = path == null ? null : path.trim();
        return trimmed == null || trimmed.isEmpty()
                ? ActuatorModelCollector.MODE_REGISTRY : ActuatorModelCollector.MODE_INVENTORY;
    }

    /**
     * Depth can only be lowered: values above the module maximum are clamped, never raised.
     */
    public static int normalizeDepth(Integer depth, int maxDepth) {
        int value = depth == null ? DEFAULT_DEPTH : depth;
        return Math.max(1, Math.min(value, Math.max(1, maxDepth)));
    }

    private static String scope(String mode, String normalizedPath, int depth) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("mode", mode);
        if (ActuatorModelCollector.MODE_INVENTORY.equals(mode)) {
            params.put("path", normalizedPath);
            params.put("depth", depth);
        }
        return ActuatorCursor.scope(params);
    }
}
