/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.auth.IUserContextExtractor;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.core.initialize.ICoreInitializer;
import io.nop.devtools.gateway.spi.ICaptureMediaStoreSpi;
import io.nop.devtools.gateway.spi.IRecordingGatewaySpi;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static io.nop.core.CoreConstants.INITIALIZER_PRIORITY_IOC;

import static io.nop.devtools.gateway.ws.DevToolsGatewayConfigs.CFG_DEVTOOLS_GATEWAY_ENABLED;
import static io.nop.devtools.gateway.ws.DevToolsGatewayConfigs.CFG_DEVTOOLS_GATEWAY_INTERCEPT_TIMEOUT_MS;
import static io.nop.devtools.gateway.ws.DevToolsGatewayConfigs.CFG_DEVTOOLS_GATEWAY_LEASE_TTL_MS;
import static io.nop.devtools.gateway.ws.DevToolsGatewayConfigs.CFG_DEVTOOLS_GATEWAY_LOG_CAPACITY;

/**
 * DevTools 网关装配（plan 2594 Phase 2，复刻 {@code DebugWebServerConfig} 模式）：
 * 开关门 {@code nop.devtools.gateway.enabled}（默认 false）；extractor/checker 缺 bean
 * 时传 null——attach 权限校验对缺失 checker fail-closed 拒绝（"无鉴权不开放"红线）。
 * 静态单例供端点适配器取用；端点适配器（宿主 WS 容器注册）随宿主集成 WI。
 */
public class DevToolsGatewayConfig implements ICoreInitializer {
    static final Logger LOG = LoggerFactory.getLogger(DevToolsGatewayConfig.class);

    private DevToolsGatewayRuntime runtime;

    @Override
    public boolean isEnabled() {
        return CFG_DEVTOOLS_GATEWAY_ENABLED.get();
    }

    @Override
    public int order() {
        // 必须晚于 IoC 容器初始化（INITIALIZER_PRIORITY_IOC = 4900）：order 为 0 时
        // BeanContainer.isInitialized() 恒为 false，extractor/checker 恒为 null，
        // session.attach 永远 ERR_DEVTOOLS_NO_AUTH（plan 2598 baseline 缺口）。
        return INITIALIZER_PRIORITY_IOC + 1;
    }

    @Override
    public void initialize() {
        IUserContextExtractor extractor = null;
        if (BeanContainer.isInitialized())
            extractor = BeanContainer.instance().tryGetBeanByType(IUserContextExtractor.class);
        if (extractor == null) {
            // 无鉴权实现可用：装配 null（fail-closed 拒绝），调试通道不因缺 bean 而开放
            LOG.warn("nop.devtools.gateway.no-user-context-extractor");
        }
        IActionAuthChecker checker = null;
        if (BeanContainer.isInitialized())
            checker = BeanContainer.instance().tryGetBeanByType(IActionAuthChecker.class);
        runtime = new DevToolsGatewayRuntime(extractor, checker,
                CFG_DEVTOOLS_GATEWAY_LEASE_TTL_MS.get(), CFG_DEVTOOLS_GATEWAY_LOG_CAPACITY.get(),
                CFG_DEVTOOLS_GATEWAY_INTERCEPT_TIMEOUT_MS.get());
        // plan 2598 Phase 5 接线验证补缺：从 IoC 按类型发现可选录制/媒体 SPI——
        // recorder 模块装配的 RecordingGatewaySpi 此前不会被 runtime 自动拾取，
        // 容器化装配下 record.* 恒 method-not-implemented
        if (BeanContainer.isInitialized()) {
            IRecordingGatewaySpi recordingSpi = BeanContainer.instance()
                    .tryGetBeanByType(IRecordingGatewaySpi.class);
            if (recordingSpi != null)
                runtime.setRecordingSpi(recordingSpi);
            ICaptureMediaStoreSpi mediaStoreSpi = BeanContainer.instance()
                    .tryGetBeanByType(ICaptureMediaStoreSpi.class);
            if (mediaStoreSpi != null)
                runtime.setMediaStoreSpi(mediaStoreSpi);
        }
        DevToolsGatewayRuntime.installSingleton(runtime);
        LOG.info("nop.devtools.gateway.initialized:leaseTtl={},logCapacity={},interceptTimeout={}",
                CFG_DEVTOOLS_GATEWAY_LEASE_TTL_MS.get(), CFG_DEVTOOLS_GATEWAY_LOG_CAPACITY.get(),
                CFG_DEVTOOLS_GATEWAY_INTERCEPT_TIMEOUT_MS.get());
    }

    @Override
    public void destroy() {
        if (runtime != null) {
            for (DevToolsSession session : runtime.sessionManager().snapshot().values()) {
                runtime.dropSession(session.sessionId());
            }
            runtime.shutdown();
        }
        DevToolsGatewayRuntime.installSingleton(null);
    }
}
