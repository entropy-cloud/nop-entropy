/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.spring.delta;

import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.stereotype.Component;

/**
 * 上下文关闭时回收 spring-delta 自己装配的 VFS。只处理所有权归本类的实例；
 * 宿主已预初始化平台或 VFS 由 {@code ConfigStarter} 拥有的场景为 no-op。
 */
@Component
public class SpringDeltaVfsLifecycle implements ApplicationListener<ContextClosedEvent> {
    @Override
    public void onApplicationEvent(ContextClosedEvent event) {
        SpringDeltaVfsDiscovery.destroyOwned();
    }
}
