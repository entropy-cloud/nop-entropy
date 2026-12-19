/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.log.logback;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.status.Status;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI7（Plan 2625）默认 logback 模板静态验证。
 *
 * <p>主模板经<b>模块文件系统路径</b>加载——类路径 lookup 会被本模块 test resources 的
 * logback.xml 遮蔽（遮蔽规避为 plan 审查 must-fix）。解析在<b>独立 LoggerContext</b>
 * 中进行，不影响当前 JVM 日志配置。</p>
 */
public class TestDefaultLogbackTemplate {

    private File mainTemplate() throws Exception {
        Path path = Path.of("src", "main", "resources", "logback.xml");
        assertTrue(Files.exists(path), "主模板 logback.xml 必须存在于 src/main/resources");
        return path.toFile();
    }

    /**
     * 主模板可被 logback Joran 解析（独立 context）且结构完整：
     * root + CONSOLE appender + pattern 含四 MDC 键。
     */
    @Test
    public void testMainTemplateParsesWithMdcKeys() throws Exception {
        File template = mainTemplate();

        LoggerContext fresh = new LoggerContext();
        JoranConfigurator configurator = new JoranConfigurator();
        configurator.setContext(fresh);
        configurator.doConfigure(template);

        // 解析无错误状态
        long errorCount = fresh.getStatusManager().getCopyOfStatusList().stream()
                .filter(s -> s.getLevel() == Status.ERROR).count();
        assertEquals(0, errorCount, "模板解析不得产生 ERROR 状态");

        ch.qos.logback.classic.Logger root = fresh.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        Appender<ILoggingEvent> console = root.getAppender("CONSOLE");
        assertNotNull(console, "root 必须挂 CONSOLE appender");

        ch.qos.logback.classic.PatternLayout layout = (ch.qos.logback.classic.PatternLayout) console.getLayout();
        String pattern = layout.getPattern();
        for (String key : new String[]{"traceId", "spanId", "nop-tenant", "nop-user"}) {
            assertTrue(pattern.contains("%X{" + key), "pattern 必须含 MDC 键 " + key);
        }
        assertEquals("INFO", fresh.getRootLogger().getLevel().toString());
    }

    /**
     * 模板文本含四 MDC 键与遮蔽语义声明（解析无关的文本断言）。
     */
    @Test
    public void testTemplateTextContainsMdcKeysAndShadowNote() throws Exception {
        String text = Files.readString(mainTemplate().toPath());
        for (String key : new String[]{"%X{traceId", "%X{spanId", "%X{nop-tenant", "%X{nop-user}"}) {
            assertTrue(text.contains(key), "模板文本必须含 " + key);
        }
        assertTrue(text.contains("应用自带 logback.xml"), "必须声明遮蔽语义");
    }
}
