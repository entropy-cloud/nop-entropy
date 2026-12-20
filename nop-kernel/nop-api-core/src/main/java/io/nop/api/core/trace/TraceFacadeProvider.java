/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.trace;

import io.nop.api.core.exceptions.NopException;

import static io.nop.api.core.ApiErrors.ERR_TRACE_FACADE_ALREADY_INITIALIZED;

/**
 * 全局 {@link TraceFacade} 持有器。默认初始化为 no-op 实现；运行时适配模块（WI2 的
 * nop-observability）启动时注册 OTel-backed 实现。
 *
 * <p>注册契约与 {@code ContextProvider} 一致：重复注册非 null 实例抛
 * {@code ERR_TRACE_FACADE_ALREADY_INITIALIZED}；替换默认实现用两段式——先
 * {@code registerInstance(null)} 注销，再注册新实例。</p>
 */
public final class TraceFacadeProvider {
    // volatile: 运行期替换 facade 时保证跨线程可见性
    private static volatile TraceFacade _instance = NoopTraceFacade.INSTANCE;

    private TraceFacadeProvider() {
    }

    /**
     * 注册全局 trace facade。默认已初始化为 no-op 实现，重复注册非 null 实例会抛
     * ERR_TRACE_FACADE_ALREADY_INITIALIZED。替换默认实现的用法是两段式：
     * 先 {@code registerInstance(null)} 注销（回到 no-op 默认），再注册新实例。
     *
     * @param facade 新的facade；传null表示注销当前实现并回到no-op默认
     */
    public static synchronized void registerInstance(TraceFacade facade) {
        if (_instance != NoopTraceFacade.INSTANCE && facade != null)
            throw new NopException(ERR_TRACE_FACADE_ALREADY_INITIALIZED);
        _instance = facade != null ? facade : NoopTraceFacade.INSTANCE;
    }

    public static TraceFacade instance() {
        return _instance;
    }
}
