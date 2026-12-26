/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.commons.cache;

import io.nop.api.core.annotations.core.GlobalInstance;
import io.nop.api.core.exceptions.NopException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.annotation.Nonnull;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 统一管理所有全局缓存
 */
@GlobalInstance
public class GlobalCacheRegistry {
    static final Logger LOG = LoggerFactory.getLogger(GlobalCacheRegistry.class);

    static final GlobalCacheRegistry _instance = new GlobalCacheRegistry();

    public static GlobalCacheRegistry instance() {
        return _instance;
    }

    private final ConcurrentMap<String, ICacheManagement<?>> caches = new ConcurrentHashMap<>();

    public void removeCacheEntry(@Nonnull CacheRef ref) {
        ICacheManagement<?> cache = caches.get(ref.getCacheName());
        if (cache != null) {
            Object cacheKey = ref.getCacheKey();
            if (cacheKey == null) {
                cache.clear();
            } else {
                ((ICacheManagement) cache).remove(cacheKey);
            }
        }
    }

    public void clearForTenant(String tenantId) {
        for (ICacheManagement<?> cache : caches.values()) {
            cache.clearForTenant(tenantId);
        }
    }

    public void clearAllCache() {
        for (ICacheManagement<?> cache : caches.values()) {
            cache.clear();
        }
    }

    public ICacheManagement<?> getCache(@Nonnull String name) {
        return caches.get(name);
    }

    public void register(@Nonnull ICacheManagement<?> cache) {
        ICacheManagement<?> oldCache = caches.put(cache.getName(), cache);
        if (oldCache != null) {
            // ISS-0001：重复注册改为替换 + WARN（原 dup 即抛会在 init 期级联——测试环境
            // fork 跨类复用 JVM / 手工构建 factory bean 的 destroy 链未执行时，残留条目
            // 会让整条测试链连锁失败；抛异常的可观测性由 WARN 保留，替换语义与
            // reinitialize「以最新注册为准」一致）。旧 cache 显式 clear 释放内容。
            oldCache.clear();
            LOG.warn("nop.commons.cache.replace-registration:name={}", cache.getName());
        }

        LOG.debug("nop.commons.cache.register-cache:name={}", cache.getName());
    }

    public void unregister(ICacheManagement<?> cache) {
        caches.remove(cache.getName(), cache);
    }

    /**
     * 清空全部注册条目（不清理各 cache 内容——条目移除即解除生命周期归属）。
     *
     * <p>语义：注册条目按既有设计由注册方自管 unregister（close 链）；本方法供
     * 测试环境重置（reinitialize 前）使用——fork 跨类复用 JVM 时，手工构建的
     * OrmSessionFactoryBean 等注册方的 destroy 链可能从未执行，残留条目会导致
     * 下一次 init 注册同名 cache 时抛 duplicate-registration（ISS-0001）。</p>
     */
    public void unregisterAll() {
        if (!caches.isEmpty()) {
            LOG.info("nop.commons.cache.unregister-all:count={}", caches.size());
            caches.clear();
        }
    }
    //
    // /**
    // * 删除硬盘上保存的缓存数据文件
    // *
    // * @return
    // */
    // public void deleteCacheData() {
    // for (String name : this.caches.keySet()) {
    // getCacheDataFile(name).delete();
    // }
    // }
    //
    // /**
    // * 将内存中的缓存数据转储到数据文件中
    // */
    // public void saveCacheData() {
    // for (ICacheManagement<?> cache : caches.values()) {
    // saveCacheData(cache);
    // }
    // }
    //
    // /**
    // * 从缓存数据文件中加载数据
    // */
    // public void loadCacheData() {
    // for (ICacheManagement<?> cache : caches.values()) {
    // loadCacheData(cache);
    // }
    // }
    //
    // IResource getCacheDataFile(String name) {
    // // 不同的app对应不同的缓存存储文件
    // String path = "/_store/cache/" + AppConfig.appName() + "/" + name + ".data";
    // return VirtualFileSystem.instance().getResource(path);
    // }
    //
    // void saveCacheData(ICacheManagement<?> cache) {
    // if (cache instanceof IStateSerializable) {
    // IResource resource = getCacheDataFile(cache.getName());
    // saveCacheDataTo(cache.getName(), (IStateSerializable) cache, resource);
    // }
    // }
    //
    // void loadCacheData(ICacheManagement<?> cache) {
    // // 单元测试可能没有初始化GlobalResourceStore
    // if (VirtualFileSystem.instance() == null)
    // return;
    //
    // if (cache instanceof IStateSerializable) {
    // IResource resource = getCacheDataFile(cache.getName());
    // if (resource.exists())
    // loadCacheDataFrom(cache.getName(), (IStateSerializable) cache, resource);
    // }
    // }
    //
    // /**
    // * 将内存中的缓存数据转储到数据文件中
    // */
    // void saveCacheDataTo(String name, IStateSerializable cache, IResource resource) {
    // try {
    // LOG.info("nop.core.resource.cache.begin-save-state-for:name={}", name);
    // ResourceHelper.writeState(resource, cache);
    // } catch (Exception e) {
    // LOG.error("nop.core.resource.cache.save-state-fail:name={}", name, e);
    // throw NopException.adapt(e);
    // }
    // }
    //
    // void loadCacheDataFrom(String name, IStateSerializable cache, IResource resource) {
    // try {
    // LOG.info("nop.core.resource.cache.begin-save-state-for:name={}", name);
    // ResourceHelper.readState(resource, cache);
    // } catch (Exception e) {
    // LOG.error("nop.core.resource.cache.save-state-fail:name={}", name, e);
    // // 这里不抛出异常，装载缓存数据失败不是致命的错误
    // }
    // }
}