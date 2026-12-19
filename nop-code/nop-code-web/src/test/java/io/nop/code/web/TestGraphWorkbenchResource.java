package io.nop.code.web;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.autotest.junit.JunitBaseTestCase;
import org.junit.jupiter.api.Test;

import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI12 图工作台静态资源存在性（plan 2635 Phase 2）：`META-INF/resources/graph/`
 * 属 web 静态资源（_vfs 之外，web 运行时按 classpath 提供），故按 classloader
 * 解析验证可打包可达（真实部署静态服务路径未验证时的兜底证据）。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        testBeansFile = "/nop/code/beans/test-mock.beans.xml")
public class TestGraphWorkbenchResource extends JunitBaseTestCase {

    private void assertExists(String classpathPath) {
        InputStream in = Thread.currentThread().getContextClassLoader()
                .getResourceAsStream(classpathPath);
        assertNotNull(in, classpathPath + " 应在 classpath 可解析");
        byte[] buf = new byte[8];
        int n = 0;
        try (InputStream is = in) {
            n = is.read(buf);
        } catch (Exception e) {
            throw new IllegalStateException(classpathPath + " 读取失败", e);
        }
        assertTrue(n > 0, classpathPath + " 应非空");
    }

    @Test
    public void testWorkbenchResourcesResolvable() {
        assertExists("META-INF/resources/graph/index.html");
        assertExists("META-INF/resources/graph/workbench.mjs");
        assertExists("META-INF/resources/graph/lib/data.js");
        assertExists("META-INF/resources/graph/vendor/cytoscape.esm.min.mjs");
        assertExists("META-INF/resources/graph/vendor/LICENSE-cytoscape.txt");
    }
}
