/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.spring.delta;

import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;

/**
 * spring-delta 自己的装配期发现入口。
 *
 * <p>{@code NopBeansRegistrar} 与 mybatis customizer 在 Spring refresh 内执行，早于宿主
 * 经 {@code ApplicationStartedEvent} 推进的完整 CoreInit，因此不能要求应用预初始化平台。
 * 这里按分层初始化契约只推进到 {@code REGISTER_COMPONENT}：配置、VFS/模块发现、xlang 与
 * 模型注册表就绪，足以让 {@code ModuleManager.findModuleResources()} 与
 * {@code DslNodeLoader} 工作；IoC/ORM/服务层均不启动，不会触发数据源别名等问题。
 *
 * <p>推进后的 level 会被 {@code CoreInitialization.initializeTo} 记住，宿主后续
 * {@code CoreInitialization.initialize()} 从该层继续，不会重复装配低层设施。
 * 若宿主已先行初始化，本入口为 no-op 且不取得生命周期所有权。
 */
public final class SpringDeltaVfsDiscovery {

    private static volatile boolean ownedBySpringDelta;

    private SpringDeltaVfsDiscovery() {
    }

    public static synchronized void ensureInitialized() {
        if (CoreInitialization.isInitialized()) {
            return;
        }
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
        ownedBySpringDelta = true;
    }

    public static synchronized void destroyOwned() {
        if (!ownedBySpringDelta) {
            return;
        }
        ownedBySpringDelta = false;
        CoreInitialization.destroy();
    }
}
