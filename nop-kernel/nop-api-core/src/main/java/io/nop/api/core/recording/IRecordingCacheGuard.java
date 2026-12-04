/**
 * Copyright (c) 2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.recording;

/**
 * 语义级录制缓存观测契约（plan 2598 Phase 1，零反向依赖的极薄接口）。
 *
 * <p>由录制模块提供实现并经 {@code IContext} 属性槽（键
 * {@link io.nop.api.core.ApiConstants#ATTR_RECORDING_CACHE_GUARD}）传递给
 * action 缓存装饰器。平台层仅依赖本接口，不感知录制实现。
 *
 * <p>语义契约（设计文档 §5.3 第 4 条）：
 * <ul>
 * <li>{@link #shouldSkipActionCache()}：录制期间必须跳过 action 结果缓存，
 * 直达底层 action，保证回放时请求真实触达业务逻辑；</li>
 * <li>{@link #onActionCacheHit(String, Object)}：非录制跳过场景下缓存命中
 * 观测回调，用于录制侧识别缓存命中流量。</li>
 * </ul>
 *
 * <p>实现方须保证方法快速返回且不抛出异常（装饰器侧不做防御性捕获时，
 * 实现自身须隔离故障）。
 */
public interface IRecordingCacheGuard {
    /**
     * 是否应跳过 action 结果缓存（录制活跃时返回 true，直达底层 action）。
     */
    boolean shouldSkipActionCache();

    /**
     * action 结果缓存命中观测回调。
     *
     * @param cacheName 缓存名
     * @param key       缓存键
     */
    void onActionCacheHit(String cacheName, Object key);
}
