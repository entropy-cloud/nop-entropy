/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.core.resource.component;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.nop.api.core.config.AppConfig;
import io.nop.core.CoreConfigs;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI6（Plan 2624）加载耗时观测验证：
 * (a) 极小阈值下 warn 事件触发（ListAppender 捕获）+ 加载行为不变；
 * (b) 缺省阈值（200ms）下毫秒级加载不触发 warn（阈值语义两路证明）；
 * (c) debug 逐次耗时日志存在。独立 manager 实例 + 新资源路径避免缓存命中干扰；
 * 阈值经 updateConfigValue 设置并 restore（AppConfig 惯例，见 TestQueryCacheEntryLimit）。
 */
public class TestComponentLoadTiming extends TestResourceComponentManager {

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Logger log = (Logger) LoggerFactory.getLogger(ResourceComponentManager.class);

    private void attachAppender() {
        appender.list.clear();
        appender.start();
        log.addAppender(appender);
    }

    @AfterEach
    void restore() {
        log.detachAppender(appender);
        appender.stop();
        AppConfig.getConfigProvider().updateConfigValue(
                CoreConfigs.CFG_COMPONENT_LOAD_SLOW_THRESHOLD, null);
    }

    private List<ILoggingEvent> warnEvents() {
        List<ILoggingEvent> ret = new java.util.ArrayList<>();
        for (ILoggingEvent e : appender.list)
            if (e.getLevel() == Level.WARN && e.getMessage().toString().startsWith("nop.core.component.load-slow"))
                ret.add(e);
        return ret;
    }

    private long debugEvents() {
        long n = 0;
        for (ILoggingEvent e : appender.list)
            if (e.getLevel() == Level.DEBUG && e.getMessage().toString().startsWith("nop.core.component.load:"))
                n++;
        return n;
    }

    /**
     * (a) 负阈值（-1）→ 任何真实耗时（含 0ms 快载）都触发 warn；加载结果不变。
     */
    @Test
    public void testTinyThresholdTriggersSlowWarn() {
        attachAppender();
        // 阈值 -1：任何非负耗时（含 0ms 的缓存级快载）都严格大于阈值 → warn 分支必经
        AppConfig.getConfigProvider().updateConfigValue(
                CoreConfigs.CFG_COMPONENT_LOAD_SLOW_THRESHOLD, -1);

        ResourceComponentManager mgr = newManager();
        Object model = mgr.loadComponentModelByUrl("/test/t1/my-file.myext");
        assertEquals("raw:/test/t1/my-file.myext", ((MyCompositeModel) model).getName());

        Object direct = mgr.loadComponentModel("/test/t2/my-file.myext");
        assertEquals("raw:/test/t2/my-file.myext", ((MyCompositeModel) direct).getName());

        assertTrue(warnEvents().size() >= 2, "极小阈值下每次加载必须触发 slow warn");
        assertTrue(debugEvents() >= 2, "debug 逐次耗时日志必须存在");
    }

    /**
     * (b) 缺省阈值（200ms）下毫秒级缓存命中加载不触发 warn（阈值两路证明）。
     */
    @Test
    public void testDefaultThresholdMillisecondLoadNoWarn() {
        attachAppender();
        // 显式 restore 到缺省 200（清理其他测试可能的动态覆盖）
        AppConfig.getConfigProvider().updateConfigValue(
                CoreConfigs.CFG_COMPONENT_LOAD_SLOW_THRESHOLD, null);

        ResourceComponentManager mgr = newManager();
        Object model = mgr.loadComponentModelByUrl("/test/t3/my-file.myext");
        assertEquals("raw:/test/t3/my-file.myext", ((MyCompositeModel) model).getName());

        assertTrue(warnEvents().isEmpty(), "毫秒级加载不应触发 slow warn");
        assertTrue(debugEvents() >= 1, "debug 逐次耗时日志必须存在");
    }
}
