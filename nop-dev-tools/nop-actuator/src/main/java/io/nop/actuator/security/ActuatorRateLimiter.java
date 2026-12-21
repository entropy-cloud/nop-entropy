/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.security;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.cache.CacheConfig;
import io.nop.commons.cache.LocalCache;
import io.nop.commons.concurrent.ratelimit.DefaultRateLimiter;

import java.time.Duration;

import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_RATE_LIMIT_MAX_KEYS;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_RATE_LIMIT_PERMITS_PER_SECOND;
import static io.nop.actuator.NopActuatorErrors.ARG_DETAIL;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_INVALID_ARGUMENT;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_RATE_LIMITED;

/**
 * Bounded, non-blocking local rate limiter keyed by {@code userId + ':' + endpointId} (design §5.4).
 * Each key owns one {@link DefaultRateLimiter}; the cache is bounded by
 * {@code nop.actuator.rate-limit.max-keys} and evicts entries after one hour without access.
 * <p>
 * Both settings are {@code IConfigReference}s and therefore dynamic (design §4.3): the rate is re-read and
 * applied to the per-key limiter on every acquire, and the cache is rebuilt when the key bound changes.
 */
public class ActuatorRateLimiter {
    static final Duration DEFAULT_EXPIRE_AFTER_ACCESS = Duration.ofHours(1);

    // One immutable snapshot: the cache and the bound it was built for are always read together,
    // so a concurrent rebuild can never pair a cache with a foreign maxKeys value.
    private volatile CacheSnapshot snapshot;

    public ActuatorRateLimiter() {
        int maxKeys = currentMaxKeys();
        this.snapshot = new CacheSnapshot(newCache(maxKeys), maxKeys);
    }

    /**
     * Acquires one permit for the user/endpoint pair without waiting. Rejects immediately when exhausted.
     */
    public void acquire(String userId, String endpointId) {
        double permitsPerSecond = currentPermitsPerSecond();
        LocalCache<String, DefaultRateLimiter> cache = cacheFor(currentMaxKeys());

        String key = userId + ':' + endpointId;
        DefaultRateLimiter limiter = cache.computeIfAbsent(key, k -> new DefaultRateLimiter(permitsPerSecond));
        applyRate(limiter, permitsPerSecond);

        if (!limiter.tryAcquire())
            throw new NopException(ERR_ACTUATOR_RATE_LIMITED);
    }

    int cachedKeyCount() {
        return (int) snapshot.cache.estimatedSize();
    }

    public void destroy() {
        // Serialized against cacheFor: a rebuild and a destroy can no longer interleave.
        synchronized (this) {
            snapshot.cache.destroy();
        }
    }

    private void applyRate(DefaultRateLimiter limiter, double permitsPerSecond) {
        // setRate preserves the bucket; it only changes the permit refill interval.
        if (limiter.getRate() != permitsPerSecond)
            limiter.setRate(permitsPerSecond);
    }

    private LocalCache<String, DefaultRateLimiter> cacheFor(int maxKeys) {
        CacheSnapshot current = snapshot;
        if (maxKeys == current.maxKeys)
            return current.cache;

        synchronized (this) {
            current = snapshot;
            if (maxKeys == current.maxKeys)
                return current.cache;

            LocalCache<String, DefaultRateLimiter> rebuilt = newCache(maxKeys);
            LocalCache<String, DefaultRateLimiter> old = current.cache;
            snapshot = new CacheSnapshot(rebuilt, maxKeys);
            // Entries of the old generation are dropped: a changed bound is a configuration change, and
            // keeping both caches would defeat the bound. Concurrent readers of the old cache are safe.
            old.destroy();
            return rebuilt;
        }
    }

    private LocalCache<String, DefaultRateLimiter> newCache(int maxKeys) {
        if (maxKeys <= 0)
            throw new NopException(ERR_ACTUATOR_INVALID_ARGUMENT)
                    .param(ARG_DETAIL, "rate-limit max-keys must be positive: " + maxKeys);

        CacheConfig config = new CacheConfig();
        config.setMaximumSize(maxKeys);
        config.setExpireAfterAccess(DEFAULT_EXPIRE_AFTER_ACCESS);
        return LocalCache.newCache("nop-actuator-rate-limiter", config);
    }

    private static final class CacheSnapshot {
        final LocalCache<String, DefaultRateLimiter> cache;
        final int maxKeys;

        CacheSnapshot(LocalCache<String, DefaultRateLimiter> cache, int maxKeys) {
            this.cache = cache;
            this.maxKeys = maxKeys;
        }
    }

    private int currentMaxKeys() {
        return CFG_ACTUATOR_RATE_LIMIT_MAX_KEYS.get();
    }

    private double currentPermitsPerSecond() {
        int permits = CFG_ACTUATOR_RATE_LIMIT_PERMITS_PER_SECOND.get();
        if (permits <= 0)
            throw new NopException(ERR_ACTUATOR_INVALID_ARGUMENT)
                    .param(ARG_DETAIL, "rate-limit permits-per-second must be positive: " + permits);
        return permits;
    }
}
