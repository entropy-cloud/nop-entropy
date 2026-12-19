/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder.ledger;

import io.nop.core.resource.component.IResourceModelLoadListener;
import io.nop.core.resource.component.ComponentModelConfig;
import io.nop.core.resource.IResourceObjectLoader;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.core.resource.component.ResourceComponentManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability-analysis-fusion WI3（Plan 2636）接线验证：RecordingModelLoadListener
 * 在真实 {@code ResourceComponentManager} 注册表可查（isInstalled），真实 load 调用产生
 * {@code recordModelResource}（计数断言，缓存命中二次调用仍通知），会话清理后 uninstall
 * 不再记账。模型类型经全局 manager 自注册 `.myext`（loader 不触 VFS，规避 fork 内
 * 容器初始化的 datasource 依赖）；全局注册在 fork 生命周期内无害且 listener 于
 * AfterEach 反注册。
 */
@NopTestConfig(enableIoc = OptionalBoolean.FALSE)
public class TestRecordingModelLoadListener {

    private final TouchLedgerStore store = new TouchLedgerStore(100);
    private final RecordingModelLoadListener listener = new RecordingModelLoadListener(store);
    private final List<IResourceModelLoadListener> junkListeners = new ArrayList<>();

    @BeforeEach
    void wireListener() {
        store.setModelLoadListener(listener);
    }

    @BeforeEach
    void registerModelType() {
        ComponentModelConfig config = new ComponentModelConfig();
        config.setModelType("test-ledger-model");
        Map<String, ComponentModelConfig.LoaderConfig> loaders = new LinkedHashMap<>();
        loaders.put("myext", new ComponentModelConfig.LoaderConfig("myext", null, null, null,
                (IResourceObjectLoader<Object>) path -> "raw:" + path));
        config.setLoaders(loaders);
        ResourceComponentManager.instanceAsManager().registerComponentModelConfig(config);
    }

    @AfterEach
    void tearDown() {
        listener.uninstall();
        store.removeSession("sess-m");
        junkListeners.clear();
    }

    /**
     * install 后真实 load 调用产生记账（touch 语义：第二次缓存命中仍记账）；会话清理后
     * uninstall 不再记账。
     */
    @Test
    public void testInstallRecordUninstall() {
        assertFalse(listener.isInstalled());
        listener.install();
        assertTrue(listener.isInstalled(), "listener registered in ResourceComponentManager registry");

        store.ledgerFor("sess-m"); // 活跃会话

        String path = "/test/ledger/one.myext";
        ResourceComponentManager.instanceAsManager().loadComponentModel(path);
        TouchLedger ledger = store.ledgerFor("sess-m");
        assertEquals(1, ledger.size(), "model touch recorded on first call");
        assertEquals(1, ledger.query().get("modelResource:" + path).count());

        // 第二次调用（缓存命中）仍记账（touch 语义）
        ResourceComponentManager.instanceAsManager().loadComponentModel(path);
        assertEquals(2, ledger.query().get("modelResource:" + path).count());

        // 会话清理 → uninstall → 不再记账
        store.removeSession("sess-m");
        assertFalse(listener.isInstalled(), "all sessions closed must uninstall listener");

        long before = ledger.query().get("modelResource:" + path).count();
        ResourceComponentManager.instanceAsManager().loadComponentModel(path);
        assertEquals(before, (long) ledger.query().get("modelResource:" + path).count(),
                "uninstalled listener must not record further touches");
    }
}
