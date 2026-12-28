/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.dsl.ConstraintDslModel;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.api.core.exceptions.NopException;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Compiled-plan cache in front of the {@link ConstraintModelCompiler}. It is NOT a second loader:
 * the authoring DTO is still loaded (and cached) by the {@link ResourceComponentManager} xdsl
 * registry; this manager caches only the compiler OUTPUT, keyed by resource path plus the backing
 * resource's last-modified timestamp, and invalidates when either changes. An explicit
 * {@link #invalidate(String)} / {@link #invalidateAll()} API is provided for callers that know a
 * resource changed without a timestamp bump.
 */
public class ConstraintModelManager {

    private static final ConstraintModelManager DEFAULT = new ConstraintModelManager(new ConstraintModelCompiler());

    private final ConstraintModelCompiler compiler;
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    private static final class CacheEntry {
        final long lastModified;
        final ConstraintModel model;

        CacheEntry(long lastModified, ConstraintModel model) {
            this.lastModified = lastModified;
            this.model = model;
        }
    }

    public ConstraintModelManager(ConstraintModelCompiler compiler) {
        this.compiler = compiler == null ? new ConstraintModelCompiler() : compiler;
    }

    /**
     * The shared default manager instance.
     */
    public static ConstraintModelManager defaultInstance() {
        return DEFAULT;
    }

    /**
     * Returns the compiled plan for the constraint model resource, hitting the cache when the
     * resource path and its last-modified timestamp are unchanged. The returned instance is
     * identical ({@code ==}) for cache hits, which makes cache behavior observable in tests.
     *
     * @throws NopException when the resource does not exist or is not a ConstraintDslModel
     * @throws ConstraintCompileException when compilation fails
     */
    public ConstraintModel compile(String resourcePath) {
        long lastModified = resourceLastModified(resourcePath);
        CacheEntry entry = cache.get(resourcePath);
        if (entry != null && entry.lastModified == lastModified)
            return entry.model;

        Object loaded = ResourceComponentManager.instance().loadComponentModel(resourcePath);
        if (!(loaded instanceof ConstraintDslModel)) {
            throw new NopException("nop-constraint:invalid-constraint-model-type", null, false, false)
                    .description("Resource is not a ConstraintDslModel: " + resourcePath + " loaded "
                            + (loaded == null ? "null" : loaded.getClass().getName()));
        }
        ConstraintModel model = compiler.compile((ConstraintDslModel) loaded);
        cache.put(resourcePath, new CacheEntry(lastModified, model));
        return model;
    }

    /**
     * Drops the cached compiled plan for the given resource path (no-op when nothing is cached).
     */
    public void invalidate(String resourcePath) {
        cache.remove(resourcePath);
    }

    /**
     * Drops all cached compiled plans.
     */
    public void invalidateAll() {
        cache.clear();
    }

    /**
     * Number of currently cached compiled plans (exposed for tests).
     */
    int cachedCount() {
        return cache.size();
    }

    private long resourceLastModified(String resourcePath) {
        IResource resource = VirtualFileSystem.instance().getResource(resourcePath);
        if (resource == null || !resource.exists()) {
            throw new NopException("nop-constraint:constraint-resource-not-found", null, false, false)
                    .description("Constraint model resource not found: " + resourcePath);
        }
        return resource.lastModified();
    }
}
