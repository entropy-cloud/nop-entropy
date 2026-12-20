/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.support;

import io.nop.actuator.model.NopActuatorLayerRef;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.resource.IResource;
import io.nop.core.resource.IResourceStore;
import io.nop.core.resource.IVirtualFileSystem;
import io.nop.core.resource.ResourceConstants;
import io.nop.core.resource.ResourceHelper;
import io.nop.core.resource.VirtualFileSystem;

import java.util.ArrayList;
import java.util.List;

import static io.nop.actuator.ActuatorConstants.LAYER_KIND_BASE;
import static io.nop.actuator.ActuatorConstants.LAYER_KIND_DELTA;
import static io.nop.actuator.ActuatorConstants.LAYER_KIND_IN_MEMORY;
import static io.nop.actuator.ActuatorConstants.LAYER_KIND_TENANT;
import static io.nop.actuator.ActuatorConstants.LAYER_KIND_UNKNOWN;
import static io.nop.actuator.NopActuatorErrors.ARG_PATH;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_INTERNAL_PATH_NOT_ALLOWED;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_INVALID_PATH;

/**
 * Single owner of path validation and layer classification (design §6.6). No endpoint writes its own rules.
 */
public final class ActuatorPathHelper {
    private ActuatorPathHelper() {
    }

    /**
     * Validates and normalizes a plain virtual path: absolute, no namespace, no backslash, no {@code .}/
     * {@code ..} segments, and not an internal {@code /_} path.
     */
    public static String normalizeVirtualPath(String path) {
        if (path == null)
            throw invalidPath(null);
        if (!path.startsWith("/"))
            throw invalidPath(path);
        if (path.indexOf(':') >= 0 || path.indexOf('\\') >= 0)
            throw invalidPath(path);

        List<String> segments = new ArrayList<>();
        for (String segment : path.split("/")) {
            if (segment.isEmpty() || ".".equals(segment))
                continue;
            if ("..".equals(segment))
                throw invalidPath(path);
            segments.add(segment);
        }

        String normalized = "/" + String.join("/", segments);
        if (normalized.startsWith("/_"))
            throw new NopException(ERR_ACTUATOR_INTERNAL_PATH_NOT_ALLOWED).param(ARG_PATH, normalized);
        return normalized;
    }

    /**
     * Validates a dump-relative path: a leading {@code /} is allowed, but traversal, backslashes, drive
     * letters and URLs are rejected, and the resolved path may not escape the dump root.
     *
     * @return the normalized dump-relative path with a leading {@code /}
     */
    public static String validateDumpPath(String path) {
        if (path == null)
            throw invalidPath(null);
        if (path.indexOf('\\') >= 0)
            throw invalidPath(path);
        if (path.matches("^[A-Za-z]:.*"))
            throw invalidPath(path);
        if (path.matches("^[A-Za-z][A-Za-z0-9+.-]*:.*"))
            throw invalidPath(path);

        String relative = path.startsWith("/") ? path.substring(1) : path;
        List<String> segments = new ArrayList<>();
        for (String segment : relative.split("/")) {
            if (segment.isEmpty() || ".".equals(segment))
                continue;
            if ("..".equals(segment))
                throw invalidPath(path);
            segments.add(segment);
        }
        return "/" + String.join("/", segments);
    }

    /**
     * Classifies which VFS layer a path belongs to. Tenant, delta, internal and null paths never touch the
     * VFS; base and in-memory do.
     */
    public static NopActuatorLayerRef classify(String rawPath) {
        if (rawPath == null)
            return null;

        if (ResourceHelper.isTenantPath(rawPath))
            return new NopActuatorLayerRef(LAYER_KIND_TENANT, tenantId(rawPath));

        if (ResourceHelper.isDeltaPath(rawPath))
            return new NopActuatorLayerRef(LAYER_KIND_DELTA, ResourceHelper.getDeltaLayerId(rawPath));

        if (rawPath.startsWith("/_"))
            return new NopActuatorLayerRef(LAYER_KIND_UNKNOWN, null);

        IVirtualFileSystem vfs = VirtualFileSystem.instance();
        IResourceStore inMemoryLayer = vfs.getInMemoryLayer();
        if (inMemoryLayer != null) {
            IResource memoryResource = inMemoryLayer.getResource(rawPath, true);
            IResource effectiveResource = vfs.getResource(rawPath, true);
            if (memoryResource != null && effectiveResource != null && memoryResource.equals(effectiveResource))
                return new NopActuatorLayerRef(LAYER_KIND_IN_MEMORY, null);
        }

        return new NopActuatorLayerRef(LAYER_KIND_BASE, null);
    }

    /**
     * plan 2650 (F-nop-actuator-02): physical locations ({@code file:/...}, {@code jar:...}) leak the
     * server directory structure. By default they are replaced by a {@code <classpath>}/{@code <jar>}
     * placeholder; {@code nop.actuator.expose-resolved-path=true} restores the raw value for debugging.
     * Values that are already VFS-relative (bean locations like {@code app.beans.xml:12}) pass through.
     */
    public static String maskResolvedPath(String physical) {
        if (physical == null || physical.isEmpty())
            return physical;
        if (io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_EXPOSE_RESOLVED_PATH.get())
            return physical;
        // keep a trailing ":line" suffix so locations stay diagnosable
        String lineSuffix = null;
        int idx = physical.lastIndexOf(':');
        if (idx > 0 && isAllDigits(physical.substring(idx + 1))) {
            lineSuffix = physical.substring(idx);
            physical = physical.substring(0, idx);
        }
        if (physical.startsWith("jar:"))
            return "<jar>" + (lineSuffix == null ? "" : lineSuffix);
        if (physical.startsWith("file:"))
            return "<classpath>" + (lineSuffix == null ? "" : lineSuffix);
        // already VFS-relative: pass the ORIGINAL value through untouched
        return physical + (lineSuffix == null ? "" : lineSuffix);
    }

    private static boolean isAllDigits(String value) {
        if (value == null || value.isEmpty())
            return false;
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i)))
                return false;
        }
        return true;
    }

    private static String tenantId(String path) {        String rest = path.substring(ResourceConstants.TENANT_PATH_PREFIX.length());
        int pos = rest.indexOf('/');
        return pos < 0 ? rest : rest.substring(0, pos);
    }

    private static NopException invalidPath(String path) {
        return new NopException(ERR_ACTUATOR_INVALID_PATH).param(ARG_PATH, String.valueOf(path));
    }
}
