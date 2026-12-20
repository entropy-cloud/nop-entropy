/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.errorstats;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.SourceLocation;

import static io.nop.api.core.ApiErrors.ERR_TRACE_ID_INDEX_ALREADY_INITIALIZED;

/**
 * 全局 {@link TraceIdIndex} 持有器（observability WI12，Plan 2629）。
 * 注册契约与 {@code ErrorStatsRegistryProvider} 一致：默认即内存实现，
 * 重复注册非 null 抛错；两段式替换。
 */
public final class TraceIdIndexProvider {
    static final SourceLocation s_loc = SourceLocation.fromClass(TraceIdIndexProvider.class);

    private static volatile TraceIdIndex instance = newTraceIdIndex();
    private static volatile boolean replaced;

    private TraceIdIndexProvider() {
    }

    static int defaultCapacity() {
        return AppConfig.varRef(s_loc, "nop.trace-index.size", Integer.class, 10000).get();
    }

    private static TraceIdIndex newTraceIdIndex() {
        return new TraceIdIndex(defaultCapacity());
    }

    public static TraceIdIndex instance() {
        return instance;
    }

    /**
     * 注册自定义索引。重复注册非 null 抛错；传 null 回到缺省内存实现（容量取配置）。
     * 原子注册（plan 2651 F-05）：check-then-set 在单一锁内完成，并发注册恰有一个赢家。
     */
    public static synchronized void registerInstance(TraceIdIndex index) {
        if (replaced && index != null)
            throw new NopException(ERR_TRACE_ID_INDEX_ALREADY_INITIALIZED);
        replaced = index != null;
        instance = index != null ? index : newTraceIdIndex();
    }
}
