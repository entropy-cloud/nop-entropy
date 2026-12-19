/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.biz.impl;

import io.nop.api.core.ApiConfigs;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.config.AppConfig;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.commons.util.FileHelper;
import io.nop.core.CoreConfigs;
import io.nop.core.resource.IResource;
import io.nop.core.resource.ResourceHelper;
import io.nop.graphql.core.GraphQLConfigs;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 钉死 GraphQL schema dump 的门控矩阵：只有 {@code nop.graphql.dump-schema-enabled} 生效，
 * {@code nop.debug} 不得产生 dump（裁定见 ai-dev/plans/2629-wi9-graphql-dump-gating.md 的 Gate Decision）。
 * <p>
 * 走真实路径 {@code delayInit()} -> {@code dumpGraphQLSchema()} -> VFS dump 命名空间 -> 文件系统，
 * 不 mock 门控、不直接断言配置常量。dump 根目录指向 {@code target/} 下的测试专属目录，每例清理，
 * 不写共享 {@code _dump/}。
 */
@NopTestConfig(enableIoc = OptionalBoolean.FALSE)
public class TestGraphQLSchemaDumpGate extends JunitBaseTestCase {
    private static final String DUMP_PATH = "/nop/main/graphql/schema.graphql";

    /**
     * 带单词边界的标记，避免未来的 {@code MyObjectXxx} 类型被误计为同一个标记。
     */
    private static final Pattern MY_OBJECT_TYPE = Pattern.compile("type MyObject\\b");

    private static final Pattern SENSITIVE_MUTATION = Pattern.compile(Pattern.quote("MyObject__sensitiveMutation"));

    /**
     * 本测试会改动的全部配置键：每例前后快照/恢复，防止污染同 JVM 的后续测试类。
     */
    private static final String[] GATE_KEYS = {
            ApiConfigs.CFG_DEBUG.getName(),
            GraphQLConfigs.CFG_GRAPHQL_DUMP_SCHEMA_ENABLED.getName(),
            GraphQLConfigs.CFG_GRAPHQL_EAGER_INIT_BIZ_OBJECT.getName(),
            CoreConfigs.CFG_RESOURCE_DUMP_ROOT_DIR.getName()
    };

    private File dumpRoot;

    private Map<String, Object> configSnapshot;

    @BeforeEach
    public void setUpDumpGate() {
        configSnapshot = new LinkedHashMap<>();
        for (String key : GATE_KEYS) {
            configSnapshot.put(key, configValue(key));
        }

        dumpRoot = getTargetFile("wi9-dump-gate");
        FileHelper.deleteAll(dumpRoot);

        setConfig(CoreConfigs.CFG_RESOURCE_DUMP_ROOT_DIR.getName(), dumpRoot.getAbsolutePath());
        // 只让 delayInit() 经过 dump 路径，不触发 eager biz-object 初始化
        setConfig(GraphQLConfigs.CFG_GRAPHQL_EAGER_INIT_BIZ_OBJECT.getName(), false);
    }

    @AfterEach
    public void tearDownDumpGate() {
        try {
            for (Map.Entry<String, Object> entry : configSnapshot.entrySet()) {
                setConfig(entry.getKey(), entry.getValue());
            }
            for (String key : GATE_KEYS) {
                assertEquals(configSnapshot.get(key), configValue(key),
                        "config key must be restored to its snapshot value after each test: " + key);
            }
        } finally {
            FileHelper.deleteAll(dumpRoot);
        }
    }

    @Test
    public void testBothDisabledWritesNothing() {
        setGate(false, false);

        delayInit();

        assertFalse(dumpResource().exists(),
                "(debug=false, dump=false): no schema file may be written");
    }

    @Test
    public void testDebugOnlyWritesNothing() {
        setGate(true, false);

        delayInit();

        // 防漂移核心格：旧实现（AppConfig.isDebugMode）会在这里写文件。
        assertFalse(dumpResource().exists(),
                "(debug=true, dump=false): nop.debug must not enable the GraphQL schema dump");
    }

    @Test
    public void testDumpFlagOnlyWritesSchema() {
        setGate(false, true);

        delayInit();

        assertSchemaWritten("(debug=false, dump=true)");
    }

    @Test
    public void testBothEnabledWritesSchemaAndSecondInitOverwrites() {
        setGate(true, true);

        delayInit();
        delayInit();

        String text = assertSchemaWritten("(debug=true, dump=true)");
        // 覆盖写而不是追加：第二次 delayInit() 后两个标记各仍只出现一次。
        assertEquals(1, count(text, MY_OBJECT_TYPE),
                "(debug=true, dump=true): 'type MyObject' must appear exactly once after a repeated delayInit()");
        assertEquals(1, count(text, SENSITIVE_MUTATION),
                "(debug=true, dump=true): 'MyObject__sensitiveMutation' must appear exactly once after a repeated delayInit()");
    }

    private String assertSchemaWritten(String coordinates) {
        IResource resource = dumpResource();
        assertTrue(resource.exists(), coordinates + ": schema file must exist when nop.graphql.dump-schema-enabled=true");
        assertTrue(resource.toFile().getAbsolutePath().startsWith(dumpRoot.getAbsolutePath()),
                coordinates + ": dump must be written under the isolated dump root " + dumpRoot);

        String text = resource.readText();
        assertFalse(text.isEmpty(), coordinates + ": dumped schema must not be empty");
        assertTrue(text.contains("type MyObject"), coordinates + ": dumped schema must contain 'type MyObject'");
        assertTrue(text.contains("MyObject__sensitiveMutation"),
                coordinates + ": dumped schema must contain 'MyObject__sensitiveMutation'");
        return text;
    }

    private void setGate(boolean debug, boolean dumpSchemaEnabled) {
        setConfig(ApiConfigs.CFG_DEBUG.getName(), debug);
        setConfig(GraphQLConfigs.CFG_GRAPHQL_DUMP_SCHEMA_ENABLED.getName(), dumpSchemaEnabled);
    }

    /**
     * 调用公开入口 {@code delayInit()}，不直接调用 package-private 的 {@code dumpGraphQLSchema()}。
     */
    private void delayInit() {
        BizObjectManager manager = new BizObjectManager();
        manager.setAutoRegisterGlobalCache(false);
        manager.setBizModelBeans(Collections.singletonList(new MyObjectBizModel()));
        manager.init();
        try {
            manager.delayInit();
        } finally {
            manager.destroy();
        }
    }

    private IResource dumpResource() {
        return ResourceHelper.getDumpResource(DUMP_PATH);
    }

    private static int count(String text, Pattern pattern) {
        Matcher matcher = pattern.matcher(text);
        int n = 0;
        while (matcher.find()) {
            n++;
        }
        return n;
    }

    private static Object configValue(String name) {
        return AppConfig.getConfigProvider().getConfigValue(name, null);
    }

    private static void setConfig(String name, Object value) {
        AppConfig.getConfigProvider().assignConfigValue(name, value);
    }
}
