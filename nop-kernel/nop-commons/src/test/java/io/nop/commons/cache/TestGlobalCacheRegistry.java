/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.commons.cache;

import jakarta.annotation.Nonnull;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

public class TestGlobalCacheRegistry {

    static class TestCacheMgmt implements ICacheManagement<String> {
        private final String name;
        final AtomicInteger clearCount = new AtomicInteger();

        TestCacheMgmt(String name) {
            this.name = name;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public void remove(@Nonnull String key) {
        }

        @Override
        public void clear() {
            clearCount.incrementAndGet();
        }

        @Override
        public CacheStats stats() {
            return null;
        }
    }

    /**
     * ISS-0001：重复注册语义从「抛 duplicate-registration」改为「替换 + WARN + 旧 cache
     * clear」——init 期抛异常会让测试链级联失败（fork 复用 JVM / 手工构建 factory bean
     * 的 destroy 链未执行时残留条目），可观测性由 WARN 保留。
     */
    @Test
    public void testRegisterDuplicateReplacesAndClearsOld() {
        GlobalCacheRegistry registry = new GlobalCacheRegistry();
        TestCacheMgmt first = new TestCacheMgmt("dup-cache");
        TestCacheMgmt second = new TestCacheMgmt("dup-cache");

        registry.register(first);
        registry.register(second);

        // 以最新注册为准
        assertSame(second, registry.getCache("dup-cache"));
        // 旧 cache 被显式 clear 释放内容
        assertEquals(1, first.clearCount.get());
    }

    @Test
    public void testUnregisterRemovesMatchingEntryOnly() {
        GlobalCacheRegistry registry = new GlobalCacheRegistry();
        TestCacheMgmt first = new TestCacheMgmt("rm-cache");
        TestCacheMgmt second = new TestCacheMgmt("rm-cache");

        registry.register(first);
        // 按 (name, 同一实例) 配对删除：不同实例不移除
        registry.unregister(second);
        assertSame(first, registry.getCache("rm-cache"));
        registry.unregister(first);
        assertNull(registry.getCache("rm-cache"));
    }

    @Test
    public void testUnregisterAllClearsEntries() {
        GlobalCacheRegistry registry = new GlobalCacheRegistry();
        TestCacheMgmt a = new TestCacheMgmt("a");
        TestCacheMgmt b = new TestCacheMgmt("b");
        registry.register(a);
        registry.register(b);

        registry.unregisterAll();

        assertNull(registry.getCache("a"));
        assertNull(registry.getCache("b"));
        // 条目移除不等于内容清理（生命周期归属仍在注册方）
        assertEquals(0, a.clearCount.get());
    }
}
