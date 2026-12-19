/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.core.resource.component;

/**
 * 组件模型加载触达监听器（observability-analysis-fusion WI3，Plan 2636）。
 *
 * <p>JDK-only 零依赖 SPI：在 {@link ResourceComponentManager} 每次模型加载调用完成时
 * 通知（<b>touch 语义</b>——缓存命中与首次真实加载同视：模型加载后永久缓存，若只记
 * 首次加载则触达账本在预热后近乎恒空，与「全量触达」语义相悖）。</p>
 *
 * <p>监听器异常被通知点隔离（WARN 记录，不中断加载）；无监听器注册时通知路径零开销。
 * 注册/反注册经 {@link ResourceComponentManager#addModelLoadListener} /
 * {@link ResourceComponentManager#removeModelLoadListener}。</p>
 */
public interface IResourceModelLoadListener {
    /**
     * @param resourcePath 模型资源路径
     * @param usedTimeMs   本次调用耗时（含缓存命中场景，通常近零）
     */
    void onModelLoaded(String resourcePath, long usedTimeMs);
}
