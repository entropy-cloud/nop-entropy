/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.errorstats;

import io.nop.api.core.exceptions.NopException;

import static io.nop.api.core.ApiErrors.ERR_ERROR_STATS_REGISTRY_ALREADY_INITIALIZED;

/**
 * 全局 {@link IErrorStatsRegistry} 持有器（observability WI11，Plan 2628）。
 * 注册契约与 {@code TraceFacadeProvider} 一致：默认即内存实现（无需注册即可工作），
 * 重复注册非 null 抛错；两段式替换。
 */
public final class ErrorStatsRegistryProvider {
    // 缺省即内存实现：hook 在未注册时也可计数
    private static volatile IErrorStatsRegistry instance = new InMemoryErrorStatsRegistry();

    private ErrorStatsRegistryProvider() {
    }

    public static IErrorStatsRegistry instance() {
        return instance;
    }

    /**
     * 注册自定义 registry。重复注册非 null 抛
     * {@code ERR_ERROR_STATS_REGISTRY_ALREADY_INITIALIZED}；传 null 回到缺省内存实现。
     */
    public static synchronized void registerInstance(IErrorStatsRegistry registry) {
        if (instance != null && !(instance instanceof InMemoryErrorStatsRegistry)
                && registry != null)
            throw new NopException(ERR_ERROR_STATS_REGISTRY_ALREADY_INITIALIZED);
        instance = registry != null ? registry : new InMemoryErrorStatsRegistry();
    }
}
