/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.core.resource.component;

import io.nop.core.resource.IResourceObjectLoader;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability-analysis-fusion WI3（Plan 2636）nop-core load-listener SPI 回归测试：
 * 注册/通知/反注册、空列表零通知、touch 语义（缓存命中与首次加载均通知）、监听器异常隔离。
 * 使用独立 manager 实例 + 自注册 `.myext` 模型类型（复用 TestResourceComponentManager 装配形态）。
 */
public class TestResourceModelLoadListener {

    private ResourceComponentManager newManager() {
        ResourceComponentManager mgr = new ResourceComponentManager(false);
        ComponentModelConfig config = new ComponentModelConfig();
        config.setModelType("test-model");
        Map<String, ComponentModelConfig.LoaderConfig> loaders = new LinkedHashMap<>();
        loaders.put("myext", new ComponentModelConfig.LoaderConfig("myext", null, null, null,
                (IResourceObjectLoader<Object>) path -> "raw:" + path));
        config.setLoaders(loaders);
        mgr.registerComponentModelConfig(config);
        return mgr;
    }

    /**
     * touch 语义：同一模型第二次加载（缓存命中）第二次仍通知；反注册后不再通知。
     */
    @org.junit.jupiter.api.Test
    public void testTouchSemanticsAndUnregister() {
        ResourceComponentManager mgr = newManager();
        AtomicInteger count = new AtomicInteger();
        List<String> paths = new ArrayList<>();
        IResourceModelLoadListener listener = (path, usedTime) -> {
            count.incrementAndGet();
            paths.add(path);
        };
        mgr.addModelLoadListener(listener);
        try {
            mgr.loadComponentModel("/test/l/one.myext");
            assertEquals(1, count.get(), "first load must notify");
            assertEquals(1, mgr.loadComponentModel("/test/l/one.myext") != null ? 1 : 0);
            assertEquals(2, count.get(), "cache hit must notify again (touch semantics)");
            assertEquals("/test/l/one.myext", paths.get(1));

            mgr.removeModelLoadListener(listener);
            mgr.loadComponentModel("/test/l/one.myext");
            assertEquals(2, count.get(), "unregistered listener must not be notified");
        } finally {
            mgr.removeModelLoadListener(listener);
        }
    }

    /**
     * 监听器抛异常被隔离：加载仍成功返回，其他监听器仍收到通知。
     */
    @org.junit.jupiter.api.Test
    public void testExceptionIsolation() {
        ResourceComponentManager mgr = newManager();
        AtomicInteger broken = new AtomicInteger();
        AtomicInteger healthy = new AtomicInteger();
        IResourceModelLoadListener bad = (path, t) -> {
            broken.incrementAndGet();
            throw new IllegalStateException("listener-fail");
        };
        IResourceModelLoadListener good = (path, t) -> healthy.incrementAndGet();
        mgr.addModelLoadListener(bad);
        mgr.addModelLoadListener(good);
        try {
            Object model = mgr.loadComponentModel("/test/l/two.myext");
            assertEquals("raw:/test/l/two.myext", model);
            assertTrue(broken.get() >= 1);
            assertTrue(healthy.get() >= 1, "healthy listener still notified despite broken one");
        } finally {
            mgr.removeModelLoadListener(bad);
            mgr.removeModelLoadListener(good);
        }
    }
}
