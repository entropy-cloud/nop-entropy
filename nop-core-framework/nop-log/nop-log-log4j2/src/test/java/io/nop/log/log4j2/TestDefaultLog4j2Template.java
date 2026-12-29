/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.log.log4j2;

import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.xml.XmlConfiguration;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI7（Plan 2625）默认 log4j2 模板静态验证。
 *
 * <p>主模板经<b>模块文件系统路径</b>加载（遮蔽规避同 logback 侧），以
 * {@link XmlConfiguration} 构造校验可被 log4j2 接受，并断言四 MDC 键。</p>
 */
public class TestDefaultLog4j2Template {

    private Path mainTemplate() throws Exception {
        Path path = Path.of("src", "main", "resources", "log4j2.xml");
        assertTrue(Files.exists(path), "主模板 log4j2.xml 必须存在于 src/main/resources");
        return path;
    }

    /**
     * 模板经 XmlConfiguration 构造成功且结构完整（root logger + CONSOLE appender + 四 MDC 键）。
     */
    @Test
    public void testMainTemplateValidXmlConfiguration() throws Exception {
        Path template = mainTemplate();
        String text = Files.readString(template);
        for (String key : new String[]{"%X{traceId", "%X{spanId", "%X{requestId", "%X{nop-module", "%X{nop-tenant", "%X{nop-user"}) {
            assertTrue(text.contains(key), "模板文本必须含 " + key);
        }
        assertTrue(text.contains("应用自带配置时本文件不生效"), "必须声明遮蔽语义");

        LoggerContext context = (LoggerContext) org.apache.logging.log4j.LogManager.getContext(false);
        Configuration reloaded = new XmlConfiguration(context,
                new org.apache.logging.log4j.core.config.ConfigurationSource(
                        java.util.Objects.requireNonNull(Files.newInputStream(template))));
        reloaded.start(); // appender 对象在 start() 时构建
        assertNotNull(reloaded.getRootLogger());
        assertTrue(reloaded.getRootLogger().getAppenders().containsKey("CONSOLE"),
                "root 必须挂 CONSOLE appender；实际 appenders=" + reloaded.getAppenders().keySet());
        assertEquals("INFO", reloaded.getRootLogger().getLevel().toString());
    }
}
