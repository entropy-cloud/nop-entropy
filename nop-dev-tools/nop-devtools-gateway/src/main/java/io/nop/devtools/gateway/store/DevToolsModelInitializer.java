/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.store;

import io.nop.api.core.util.ICancellable;
import io.nop.core.initialize.ICoreInitializer;
import io.nop.core.resource.component.ComponentModelConfig;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.xlang.initialize.DslJsonResourceLoader;

import static io.nop.core.CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT;

/**
 * 注册 {@code devtools-baseline} 模型类型（plan 2598 WI2）。
 *
 * <p>按 Nop 平台规范，模型文件一律经 VFS 解析并由
 * {@link ResourceComponentManager} 统一加载：注册后
 * {@code ResourceComponentManager.instance().loadComponentModel("/nop/devtools/baseline/{key}.devtools-baseline.json")}
 * 即自动获得 xdef 校验、x:extends delta 定制、按 lastModified 的缓存失效。
 *
 * <p>初始化顺序取 {@link io.nop.core.CoreConstants#INITIALIZER_PRIORITY_REGISTER_COMPONENT}：
 * 晚于 XLANG 基础注册（xdef 解析器就绪）、早于 IoC 容器初始化。
 */
public class DevToolsModelInitializer implements ICoreInitializer {
    public static final String BASELINE_XDEF_PATH = "/nop/schema/devtools/baseline.xdef";

    private ICancellable registered;

    @Override
    public int order() {
        return INITIALIZER_PRIORITY_REGISTER_COMPONENT;
    }

    @Override
    public boolean isEnabled() {
        // 幂等：模型类型已注册时跳过（装配多次或测试复用容器时重复注册会被 Guard 拒绝）
        return !ResourceComponentManager.instance().getAllModelConfigs()
                .containsKey(DevToolsVfsStore.MODEL_TYPE_BASELINE);
    }

    @Override
    public void initialize() {
        ComponentModelConfig config = new ComponentModelConfig();
        config.setModelType(DevToolsVfsStore.MODEL_TYPE_BASELINE);
        config.setXdefPath(BASELINE_XDEF_PATH);
        // loader 的 fileType 必须等于「第一个点之后」的文件名后缀（见 DevToolsVfsStore.BASELINE_FILE_TYPE）
        config.loader(DevToolsVfsStore.BASELINE_FILE_TYPE, new ComponentModelConfig.LoaderConfig(
                "xdsl-loader", null, BASELINE_XDEF_PATH, null,
                new DslJsonResourceLoader(BASELINE_XDEF_PATH, null)));
        registered = ResourceComponentManager.instance().registerComponentModelConfig(config);
    }

    @Override
    public void destroy() {
        if (registered != null) {
            registered.cancel();
            registered = null;
        }
    }
}
