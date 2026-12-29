/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder.ledger;

import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.context.IContextProvider;
import io.nop.core.context.IServiceContext;
import io.nop.api.core.exceptions.NopException;
import io.nop.biz.api.IBizObject;
import io.nop.biz.decorator.IActionDecoratorCollector;
import io.nop.biz.impl.BizObjectImpl;
import io.nop.biz.impl.BizObjectManager;
import io.nop.core.context.action.IServiceActionDecorator;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.component.ComponentModelConfig;
import io.nop.core.resource.IResourceObjectLoader;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.devtools.gateway.store.DevToolsVfsStore;
import io.nop.devtools.recorder.RecordingConstants;
import io.nop.devtools.recorder.RecordingContext;
import io.nop.devtools.recorder.RecordingGatewaySpi;
import io.nop.devtools.recorder.RecordingSessionManager;
import io.nop.devtools.recorder.LiveRecordingSession;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability-analysis-fusion WI3（Plan 2636）端到端：record.start → 录制上下文注入 →
 * biz invoke（真实 BizObjectManager 装配链）+ 模型加载 → record.stop → blob 落盘。
 * 含采样路径隔离证明（无 OTel 参与，dataSource=full）与 blob 内容寻址核验。
 */
public class TestTouchLedgerEndToEnd {

    @TempDir
    File tempDir;

    private RecordingSessionManager sessionManager;
    private RecordingGatewaySpi spi;
    private TouchLedgerStore store;
    private BizObjectManager bizManager;

    @BeforeAll
    static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    @AfterEach
    void tearDown() {
        ContextProvider.setContextAttr(RecordingConstants.ATTR_RECORDING_CONTEXT, null);
        if (bizManager != null)
            bizManager.destroy();
        if (sessionManager != null)
            sessionManager.shutdown();
    }

    private void setupRecording() {
        sessionManager = new RecordingSessionManager();
        store = new TouchLedgerStore(100);
        RecordingModelLoadListener modelListener = new RecordingModelLoadListener(store);
        store.setModelLoadListener(modelListener);
        DevToolsVfsStore vfsStore = new DevToolsVfsStore(tempDir);
        TouchLedgerBlobWriter writer = new TouchLedgerBlobWriter(vfsStore);
        spi = new RecordingGatewaySpi(sessionManager, null, null);
        spi.setTouchLedgerStore(store);
        spi.setTouchLedgerBlobWriter(writer);

        // biz 装配链复刻 TestBizTouchSpanRuntime：真实 BizObjectManager + by-type collector
        bizManager = new BizObjectManager();
        bizManager.setAutoRegisterGlobalCache(false);
        bizManager.setBizModelBeans(Collections.singletonList(new RecorderE2EBizModel()));
        TouchLedgerActionDecoratorCollector collector = new TouchLedgerActionDecoratorCollector(store);
        bizManager.setActionDecoratorCollectors(
                Collections.singletonList((IActionDecoratorCollector) collector));
        bizManager.init();
    }

    /**
     * 完整路径：start → 注入录制上下文 → invoke biz action + 加载模型 → stop →
     * 磁盘 blob 含 bizAction 与 modelResource 两类触达键，dataSource=full。
     */
    @Test
    public void testEndToEndStartInvokeStopBlob() throws Exception {
        setupRecording();

        String recordingSessionId = spi.start("e2e-sess", "tester", null);
        LiveRecordingSession live = sessionManager.require(recordingSessionId);
        RecordingContext rc = new RecordingContext(live);
        ContextProvider.setContextAttr(RecordingConstants.ATTR_RECORDING_CONTEXT, rc);

        // biz invoke（本地 method_invoke 路径，不经 RPC/GraphQL 入站链）
        BizObjectImpl bizObj = (BizObjectImpl) bizManager.getBizObject("RecorderE2E");
        bizObj.method_invoke("query", new Object[]{Collections.singletonMap("id", "1"), null,
                serviceContext()}, null);

        // 模型触达：全局 manager 注册测试模型类型并加载（缓存命中语义由 Phase 2 测试覆盖）
        registerTestModelType();
        ResourceComponentManager.instanceAsManager().loadComponentModel("/test/ledger/e2e.myext");

        Map<String, Object> stopPayload = spi.stop(recordingSessionId);
        String ledgerId = (String) stopPayload.get("touchLedgerId");
        assertNotNull(ledgerId, "stop payload must carry touchLedgerId");

        File blob = new File(tempDir, "nop/devtools/touch-ledger/" + ledgerId + ".json");
        assertTrue(blob.exists(), "blob must be persisted under touch-ledger dir");
        String content = new String(Files.readAllBytes(blob.toPath()), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(content.contains("RecorderE2E__query"), "blob must contain biz touch key; content=" + content);
        assertTrue(content.contains("/test/ledger/e2e.myext"), "blob must contain model touch key");
        assertTrue(content.contains("\"dataSource\":\"full\""), "blob must declare full (bypass sampler)");

        // 内存态已清理：同会话再次记账不产生新条目
        assertEquals(0, store.activeSessionIds().size());
    }

    /**
     * blob 内容寻址：同 union 集两次 stop 产出同 ledgerId（去重复用）。
     */
    @Test
    public void testBlobContentAddressingDedup() {
        setupRecording();
        TouchLedger ledger = store.ledgerFor("sess-c");
        ledger.record(TouchLedger.KIND_BIZ_ACTION, "A__x", "sess-c");
        TouchLedgerBlobWriter writer = new TouchLedgerBlobWriter(new DevToolsVfsStore(tempDir));

        String id1 = writer.write(ledger, "sess-c", 0, 1);
        // 注意：真实时间戳会变，这里以固定窗口断言去重（count 不变、窗口不变）
        String id2 = writer.write(ledger, "sess-c", 0, 1);
        assertEquals(id1, id2, "same union content must dedup to same ledgerId");
    }


    /**
     * blob 级 merge：两个已落盘 blob → merge 产出新内容寻址 blob，union 并集
     * （含来源会话保留）。修复 WI3 closure audit Major：merge 读路径走
     * touch-ledger 目录（getMedia 读 /media/ 恒 miss）。
     */
    @Test
    public void testBlobLevelMerge() {
        DevToolsVfsStore vfsStore = new DevToolsVfsStore(tempDir);
        TouchLedgerBlobWriter writer = new TouchLedgerBlobWriter(vfsStore);
        TouchLedgerStore localStore = new TouchLedgerStore(100);

        TouchLedger a = localStore.ledgerFor("sess-a");
        a.record(TouchLedger.KIND_BIZ_ACTION, "A__x", "sess-a");
        String idA = writer.write(a, "sess-a", 0, 1);
        byte[] written = vfsStore.getContent(TouchLedgerBlobWriter.VFS_TOUCH_LEDGER_DIR, idA + ".json");
        org.junit.jupiter.api.Assertions.assertNotNull(written,
                "written blob must be readable back via getContent; tempDir=" + tempDir);

        TouchLedger b = new TouchLedger(100);
        b.record(TouchLedger.KIND_BIZ_ACTION, "B__y", "sess-b");
        String idB = writer.write(b, "sess-b", 0, 1);

        String mergedId = writer.merge(idA, idB);
        byte[] mergedBytes = vfsStore.getContent(TouchLedgerBlobWriter.VFS_TOUCH_LEDGER_DIR,
                mergedId + ".json");
        org.junit.jupiter.api.Assertions.assertNotNull(mergedBytes, "merged blob must exist on disk");
        String content = new String(mergedBytes, java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(content.contains("A__x") && content.contains("B__y"), "merge must union both keys");
        assertTrue(content.contains("sess-a") && content.contains("sess-b"), "merge must keep source sessions");
    }
    /**
     * 采样路径隔离：无 OTel/无 span 参与（collector 不依赖 TraceFacade），账本独立完整——
     * 本测试整体即证明（biz invoke 未注册任何 trace 门面）。
     */
    @Test
    public void testLedgerIndependentOfSampling() throws Exception {
        setupRecording();
        String recordingSessionId = spi.start("e2e-sess2", "tester", null);
        RecordingContext rc = new RecordingContext(sessionManager.require(recordingSessionId));
        ContextProvider.setContextAttr(RecordingConstants.ATTR_RECORDING_CONTEXT, rc);

        BizObjectImpl bizObj = (BizObjectImpl) bizManager.getBizObject("RecorderE2E");
        bizObj.method_invoke("query", new Object[]{Collections.singletonMap("id", "2"), null,
                serviceContext()}, null);

        assertEquals(1, store.ledgerFor(recordingSessionId).size(),
                "ledger records without any OTel involvement");
        spi.stop(recordingSessionId);
    }

    private void registerTestModelType() {
        // 幂等：fork 内全局 manager 跨测试类存活，重复注册显式失败（Invalid）——已注册则跳过
        if (ResourceComponentManager.instanceAsManager().getAllModelConfigs()
                .containsKey("test-ledger-model"))
            return;
        ComponentModelConfig config = new ComponentModelConfig();
        config.setModelType("test-ledger-model");
        Map<String, ComponentModelConfig.LoaderConfig> loaders = new LinkedHashMap<>();
        loaders.put("myext", new ComponentModelConfig.LoaderConfig("myext", null, null, null,
                (IResourceObjectLoader<Object>) path -> "raw:" + path));
        config.setLoaders(loaders);
        ResourceComponentManager.instanceAsManager().registerComponentModelConfig(config);
    }

    private static IServiceContext serviceContext() {
        return (IServiceContext) java.lang.reflect.Proxy.newProxyInstance(
                TestTouchLedgerEndToEnd.class.getClassLoader(),
                new Class[]{IServiceContext.class},
                (proxy, method, args) -> {
                    Class<?> type = method.getReturnType();
                    if (!type.isPrimitive())
                        return null;
                    if (type == boolean.class)
                        return false;
                    if (type == long.class)
                        return 0L;
                    return null;
                });
    }
}
