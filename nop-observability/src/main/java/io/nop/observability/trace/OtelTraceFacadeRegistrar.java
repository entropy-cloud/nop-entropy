/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.observability.trace;

import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.api.core.trace.TraceScope;

import java.util.Map;

/**
 * IoC 装配入口：容器启动时把 {@link OtelTraceFacade} 注册到门面持有器，
 * 使业务埋点（WI4+）经 {@code TraceFacadeProvider.instance()} 拿到 OTel 实现。
 *
 * <p>注册契约遵循 {@code TraceFacadeProvider}：两段式（先 null 注销再注册）由
 * {@link #init()} 内部完成，重复启动安全。</p>
 */
public class OtelTraceFacadeRegistrar {
    private final OtelTraceFacade facade = new OtelTraceFacade();

    /**
     * 由 beans.xml init 调用。先注销（回到 no-op）再注册 OTel 实现，幂等。
     */
    public void init() {
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(facade);
    }

    /**
     * 容器销毁时回到 no-op 默认，保证销毁顺序上的读取安全。
     * 自建 SDK 的 provider/exporter 一并 shutdown，不泄漏 gRPC/批处理线程（plan 2651 F-02）。
     */
    public void destroy() {
        TraceFacadeProvider.registerInstance(null);
        facade.close();
    }

    /**
     * 供测试/高级装配：以给定属性开启一个 OTel span 作用域（等价 facade.startSpan）。
     */
    public TraceScope startSpan(String name, Map<String, Object> attributes) {
        return facade.startSpan(name, attributes);
    }
}
