/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.endpoint;

import io.nop.actuator.collect.ActuatorVfsCollector;
import io.nop.actuator.model.NopActuatorVfsEntryResult;
import io.nop.actuator.support.ActuatorCursor;
import io.nop.actuator.support.ActuatorPathHelper;
import io.nop.actuator.support.ActuatorRuntime;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.Name;
import io.nop.api.core.annotations.core.Optional;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.core.context.IServiceContext;
import io.nop.core.resource.VirtualFileSystem;

import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_VFS_DEPTH;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_VFS_ENTRIES;
import static io.nop.actuator.ActuatorConstants.BIZ_MODEL_NAME;

/**
 * VFS browsing endpoint (design §7.8): read-only listing of a virtual path with layer classification.
 * Parameters pass through the single normalization entry.
 */
@BizModel(BIZ_MODEL_NAME)
public class NopActuatorVfsEndpoint extends AbstractNopActuatorEndpoint {
    public static final String DEFAULT_PATH = "/";
    public static final int DEFAULT_DEPTH = 1;
    public static final int DEFAULT_LIMIT = 100;

    private final ActuatorVfsCollector collector = new ActuatorVfsCollector();

    public NopActuatorVfsEndpoint(ActuatorRuntime runtime) {
        super(runtime, "vfs");
    }

    @BizQuery
    @Auth(roles = "admin,nop-admin")
    public NopActuatorVfsEntryResult vfs(@Name("path") @Optional String path,
                                         @Name("depth") @Optional Integer depth,
                                         @Name("stat") @Optional Boolean stat,
                                         @Name("limit") @Optional Integer limit,
                                         @Name("cursor") @Optional String cursor,
                                         IServiceContext context) {
        return execute(context, null, (budget, meta) -> {
            String normalizedPath = ActuatorPathHelper.normalizeVirtualPath(normalizePath(path));
            int normalizedDepth = normalizeDepth(depth, CFG_ACTUATOR_MAX_VFS_DEPTH.get());
            boolean withStat = stat != null && stat;
            int effectiveLimit = runtime.clampLimit(normalizeLimit(limit),
                    CFG_ACTUATOR_MAX_VFS_ENTRIES.get(), meta);
            String after = cursor == null ? null : ActuatorCursor.decode(cursor, getEndpointId(),
                    ActuatorVfsCollector.scope(normalizedPath, normalizedDepth, withStat));
            return collector.collect(budget, meta, VirtualFileSystem.instance(), normalizedPath,
                    normalizedDepth, withStat, effectiveLimit, after, CFG_ACTUATOR_MAX_VFS_ENTRIES.get());
        });
    }

    /**
     * Single parameter normalization entry: an absent or blank path means the root.
     */
    public static String normalizePath(String path) {
        String trimmed = path == null ? null : path.trim();
        return trimmed == null || trimmed.isEmpty() ? DEFAULT_PATH : trimmed;
    }

    /**
     * Depth can only be lowered: values above the module maximum are clamped, never raised.
     */
    public static int normalizeDepth(Integer depth, int maxDepth) {
        int value = depth == null ? DEFAULT_DEPTH : depth;
        return Math.max(1, Math.min(value, Math.max(1, maxDepth)));
    }

    /**
     * Explicit endpoint default (design §7.8): 100, not the module default page size of 50.
     */
    public static int normalizeLimit(Integer limit) {
        return limit == null ? DEFAULT_LIMIT : limit;
    }
}
