/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder.ledger;

import io.nop.api.core.context.ContextProvider;
import io.nop.biz.decorator.IActionDecoratorCollector;
import io.nop.biz.impl.BizObjectImpl;
import io.nop.biz.impl.BizObjectManager;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.context.IServiceContext;
import io.nop.core.resource.component.ComponentModelConfig;
import io.nop.core.resource.IResourceObjectLoader;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.devtools.gateway.store.DevToolsVfsStore;
import io.nop.devtools.recorder.LiveRecordingSession;
import io.nop.devtools.recorder.RecordingConstants;
import io.nop.devtools.recorder.RecordingContext;
import io.nop.devtools.recorder.RecordingGatewaySpi;
import io.nop.devtools.recorder.RecordingSessionManager;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability-analysis-fusion WI4（Plan 2637）端到端：record.start → 录制上下文内
 * 真实 biz invoke（BizObjectManager 装配链）+ 模型加载 → record.stop 落 blob → 经
 * DevTouchLedger 查询面 getLedger/aggregate 读回；两会话 merge + sessionId 过滤；
 * 诚实信封（dataSource=full / captureWindow / droppedCount）可查询。
 * 装配形态复刻 TestTouchLedgerEndToEnd（脱离容器，WI3 deviation-3 裁定）。
 */
public class TestTouchLedgerQueryEndToEnd {

    @TempDir
    File tempDir;

    private RecordingSessionManager sessionManager;
    private RecordingGatewaySpi spi;
    private TouchLedgerStore store;
    private BizObjectManager bizManager;
    private TouchLedgerQueryBizModel query;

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

    private void setup() {
        sessionManager = new RecordingSessionManager();
        store = new TouchLedgerStore(100);
        RecordingModelLoadListener modelListener = new RecordingModelLoadListener(store);
        store.setModelLoadListener(modelListener);
        DevToolsVfsStore vfsStore = new DevToolsVfsStore(tempDir);
        TouchLedgerBlobWriter writer = new TouchLedgerBlobWriter(vfsStore);
        spi = new RecordingGatewaySpi(sessionManager, null, null);
        spi.setTouchLedgerStore(store);
        spi.setTouchLedgerBlobWriter(writer);
        query = new TouchLedgerQueryBizModel(vfsStore);

        bizManager = new BizObjectManager();
        bizManager.setAutoRegisterGlobalCache(false);
        bizManager.setBizModelBeans(Collections.singletonList(new RecorderE2EBizModel()));
        IActionDecoratorCollector collector = new TouchLedgerActionDecoratorCollector(store);
        bizManager.setActionDecoratorCollectors(
                Collections.singletonList((IActionDecoratorCollector) collector));
        bizManager.init();
    }

    private void attachRecordingContext(String sessionId) {
        LiveRecordingSession live = sessionManager.require(sessionId);
        ContextProvider.setContextAttr(RecordingConstants.ATTR_RECORDING_CONTEXT,
                new RecordingContext(live));
    }

    private void invokeQueryAction(String sessionId) throws Exception {
        attachRecordingContext(sessionId);
        BizObjectImpl bizObj = (BizObjectImpl) bizManager.getBizObject("RecorderE2E");
        bizObj.method_invoke("query", new Object[]{Collections.singletonMap("id", "9"), null,
                serviceContext()}, null);
    }

    private void loadTestModel() {
        registerTestModelType();
        ResourceComponentManager.instanceAsManager().loadComponentModel("/test/ledger/qe2e.myext");
    }

    private void registerTestModelType() {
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
                TestTouchLedgerQueryEndToEnd.class.getClassLoader(),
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

    /**
     * 端到端（Minimum Rules #22）：record.start → 录制上下文内真实 biz invoke + 模型
     * 加载 → record.stop → DevTouchLedger.getLedger/aggregate 读回两类触达键；
     * 诚实信封（dataSource=full / captureWindow）原样可查。
     */
    @Test
    public void testEndToEndStartInvokeStopQuery() throws Exception {
        setup();
        String sessionId = spi.start("qe2e-1", "tester", null);
        invokeQueryAction(sessionId);
        loadTestModel();
        Map<String, Object> stopPayload = spi.stop(sessionId);
        String ledgerId = (String) stopPayload.get("touchLedgerId");
        assertNotNull(ledgerId);

        Map<String, Object> ledger = query.getLedger(ledgerId);
        assertEquals("full", ledger.get("dataSource"));
        assertEquals(0, ((Number) ledger.get("droppedCount")).intValue());
        assertTrue(((Number) ledger.get("captureWindowStartMs")).longValue() > 0,
                "capture window start must be recorded (honest envelope)");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> entries = (List<Map<String, Object>>) ledger.get("entries");
        assertEquals(2, entries.size(), "biz + model two touch keys");

        List<Map<String, Object>> all = query.aggregate(ledgerId, null, null);
        assertEquals(2, all.size());
        List<Map<String, Object>> bizOnly = query.aggregate(ledgerId, "bizAction", null);
        assertEquals(1, bizOnly.size());
        assertEquals("RecorderE2E__query", bizOnly.get(0).get("touchKey"));
        List<Map<String, Object>> modelOnly = query.aggregate(ledgerId, "modelResource", null);
        assertEquals(1, modelOnly.size());
        assertEquals("/test/ledger/qe2e.myext", modelOnly.get(0).get("touchKey"));
    }

    /**
     * 两会话分别 stop → merge → sessionId 过滤只保留来源会话触达键。
     */
    @Test
    public void testTwoSessionMergeAndSessionFilter() throws Exception {
        setup();
        // spi.start 返回生成的 recordingSessionId（UUID 形态），sourceSessions 以它为准
        String ridA = spi.start("qe2e-a", "tester", null);
        invokeQueryAction(ridA);
        String idA = (String) spi.stop(ridA).get("touchLedgerId");

        String ridB = spi.start("qe2e-b", "tester", null);
        invokeQueryAction(ridB);
        String idB = (String) spi.stop(ridB).get("touchLedgerId");

        String mergedId = query.merge(java.util.Arrays.asList(idA, idB));
        Map<String, Object> merged = query.getLedger(mergedId);
        assertNotNull(merged.get("entries"));

        // 会话过滤：merge 后按录制会话 id 过滤只含对应触达键
        List<Map<String, Object>> onlyA = query.aggregate(mergedId, "bizAction", ridA);
        assertEquals(1, onlyA.size(), "merged entries=" + query.getLedger(mergedId));
        assertEquals("RecorderE2E__query", onlyA.get(0).get("touchKey"));
        List<String> sessions = castSessions(onlyA.get(0));
        assertTrue(sessions.contains(ridA) && sessions.contains(ridB),
                "merged entry keeps both source sessions");

        // 按 ridB 过滤同键（union 后同键双来源）
        List<Map<String, Object>> onlyB = query.aggregate(mergedId, "bizAction", ridB);
        assertEquals(1, onlyB.size());
    }

    @SuppressWarnings("unchecked")
    private static List<String> castSessions(Map<String, Object> entry) {
        return (List<String>) entry.get("sourceSessions");
    }
}
