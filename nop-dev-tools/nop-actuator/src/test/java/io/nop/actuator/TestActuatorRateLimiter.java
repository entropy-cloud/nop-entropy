/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.security.ActuatorRateLimiter;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.cache.LocalCache;
import io.nop.commons.concurrent.ratelimit.DefaultRateLimiter;
import io.nop.core.unittest.BaseTestCase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_RATE_LIMIT_MAX_KEYS;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_RATE_LIMIT_PERMITS_PER_SECOND;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bounded, non-blocking and per-user rate limiting, including dynamic config application. The cache is
 * observed through the production field by reflection: the test lives in {@code io.nop.actuator} while the
 * accessor is package-private in {@code io.nop.actuator.security}, and the production API must not be widened
 * for tests.
 */
public class TestActuatorRateLimiter {
    private ActuatorRateLimiter limiter;

    @BeforeEach
    public void setUp() {
        BaseTestCase.setTestConfig(CFG_ACTUATOR_RATE_LIMIT_PERMITS_PER_SECOND.getName(), 1);
        BaseTestCase.setTestConfig(CFG_ACTUATOR_RATE_LIMIT_MAX_KEYS.getName(), 2);
        limiter = new ActuatorRateLimiter();
    }

    @AfterEach
    public void tearDown() {
        if (limiter != null)
            limiter.destroy();
        BaseTestCase.clearTestConfig(CFG_ACTUATOR_RATE_LIMIT_PERMITS_PER_SECOND.getName());
        BaseTestCase.clearTestConfig(CFG_ACTUATOR_RATE_LIMIT_MAX_KEYS.getName());
    }

    @Test
    public void testFirstPassesSecondRejectedImmediately() {
        limiter.acquire("u1", "endpoint-a");

        NopException e = assertThrows(NopException.class, () -> limiter.acquire("u1", "endpoint-a"));
        assertEquals("nop.err.actuator.rate-limited", e.getErrorCode());
    }

    @Test
    public void testKeysAreIsolatedPerUser() {
        limiter.acquire("u1", "endpoint-a");
        limiter.acquire("u2", "endpoint-a");
        limiter.acquire("u1", "endpoint-b");
    }

    @Test
    public void testCacheIsBounded() throws Exception {
        assertEquals(2, cache().getConfig().getMaximumSize());
        for (int i = 0; i < 100; i++) {
            limiter.acquire("k" + i, "endpoint-a");
        }

        // Caffeine runs eviction maintenance asynchronously; force a maintenance pass so the
        // observation of the configured bound is deterministic instead of timing dependent.
        cache().refreshConfig();
        assertTrue(cachedKeyCount() <= 2, "cache must stay bounded, was " + cachedKeyCount());
    }

    @Test
    public void testRejectionDoesNotIncreaseSuccessCount() throws Exception {
        limiter.acquire("u1", "endpoint-a");
        assertThrows(NopException.class, () -> limiter.acquire("u1", "endpoint-a"));

        DefaultRateLimiter entry = cache().getIfPresent("u1:endpoint-a");
        assertEquals(1, entry.getAcquireSuccessCount());
        assertEquals(1, entry.getAcquireFailCount());
    }

    @Test
    public void testCallReturnsOnCallerThreadWithoutQueueing() {
        // tryAcquire(1, 0) returns immediately; a queued implementation would not throw on the same thread.
        limiter.acquire("u1", "endpoint-a");
        assertThrows(NopException.class, () -> limiter.acquire("u1", "endpoint-a"));
    }

    @Test
    public void testRuntimeRateChangeAppliesToExistingBucket() throws Exception {
        limiter.acquire("u1", "endpoint-a");
        DefaultRateLimiter entry = cache().getIfPresent("u1:endpoint-a");
        assertEquals(1.0, entry.getPermitsPerSecond(), 1e-9);

        BaseTestCase.setTestConfig(CFG_ACTUATOR_RATE_LIMIT_PERMITS_PER_SECOND.getName(), 7);
        assertThrows(NopException.class, () -> limiter.acquire("u1", "endpoint-a"));

        assertSame(entry, cache().getIfPresent("u1:endpoint-a"), "the bucket must be preserved");
        assertEquals(7.0, entry.getPermitsPerSecond(), 1e-9, "runtime rate change must take effect");
    }

    @Test
    public void testRuntimeMaxKeysChangeRebuildsCache() throws Exception {
        limiter.acquire("u1", "endpoint-a");
        LocalCache<String, DefaultRateLimiter> before = cache();

        BaseTestCase.setTestConfig(CFG_ACTUATOR_RATE_LIMIT_MAX_KEYS.getName(), 1);
        // The rebuilt cache starts with a fresh bucket, so the same key passes again.
        limiter.acquire("u1", "endpoint-a");

        assertNotSame(before, cache(), "cache must be rebuilt when max-keys changes");
        assertEquals(1, cache().getConfig().getMaximumSize());
        assertEquals(1, cachedKeyCount());
    }

    private int cachedKeyCount() throws Exception {
        return (int) cache().estimatedSize();
    }

    @SuppressWarnings("unchecked")
    private LocalCache<String, DefaultRateLimiter> cache() throws Exception {
        Field field = ActuatorRateLimiter.class.getDeclaredField("snapshot");
        field.setAccessible(true);
        Object snapshot = field.get(limiter);
        Field cacheField = snapshot.getClass().getDeclaredField("cache");
        cacheField.setAccessible(true);
        return (LocalCache<String, DefaultRateLimiter>) cacheField.get(snapshot);
    }
}
