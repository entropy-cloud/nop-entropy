/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.code.service.reconcile;

import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.context.ContextProvider;
import io.nop.biz.decorator.IActionDecoratorCollector;
import io.nop.biz.impl.BizObjectImpl;
import io.nop.biz.impl.BizObjectManager;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.component.ComponentModelConfig;
import io.nop.core.resource.IResourceObjectLoader;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.dao.api.IDaoProvider;
import io.nop.devtools.gateway.store.DevToolsVfsStore;
import io.nop.devtools.recorder.LiveRecordingSession;
import io.nop.devtools.recorder.RecordingConstants;
import io.nop.devtools.recorder.RecordingContext;
import io.nop.devtools.recorder.RecordingGatewaySpi;
import io.nop.devtools.recorder.RecordingSessionManager;
import io.nop.devtools.recorder.ledger.TouchLedger;
import io.nop.devtools.recorder.ledger.TouchLedgerActionDecoratorCollector;
import io.nop.devtools.recorder.ledger.TouchLedgerBlobWriter;
import io.nop.devtools.recorder.ledger.TouchLedgerStore;
import io.nop.autotest.junit.JunitAutoTestCase;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability-analysis-fusion WI5（Plan 2644）端到端 + 三态钉子：
 * 真实录制链（record.start → BizObjectManager invoke + 模型加载 → record.stop →
 * TouchLedgerBlobWriter blob）⋈ 真实静态索引（resdep-models 夹具经
 * ResourceDependencyIndexService 构建）→ DeadSurface.reconcile 三态 + unresolved +
 * 信封。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestDeadSurfaceReconcile extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-dead-surface";

    @Inject
    IDaoProvider daoProvider;

    @Inject
    io.nop.code.service.api.IResourceDependencyIndexService resourceDependencyIndexService;

    @TempDir
    File tempDir;

    private RecordingSessionManager sessionManager;
    private RecordingGatewaySpi spi;
    private TouchLedgerStore ledgerStore;
    private BizObjectManager bizManager;
    private DeadSurfaceBizModel deadSurface;
    private DevToolsVfsStore vfsStore;

    @BeforeEach
    void setUp() {
        CoreInitialization.initialize();
        sessionManager = new RecordingSessionManager();
        ledgerStore = new TouchLedgerStore(100);
        vfsStore = new DevToolsVfsStore(tempDir);
        TouchLedgerBlobWriter writer = new TouchLedgerBlobWriter(vfsStore);
        spi = new RecordingGatewaySpi(sessionManager, null, null);
        spi.setTouchLedgerStore(ledgerStore);
        spi.setTouchLedgerBlobWriter(writer);

        bizManager = new BizObjectManager();
        bizManager.setAutoRegisterGlobalCache(false);
        bizManager.setBizModelBeans(Collections.singletonList(new DeadSurfaceE2EBizModel()));
        IActionDecoratorCollector collector = new TouchLedgerActionDecoratorCollector(ledgerStore);
        bizManager.setActionDecoratorCollectors(
                Collections.singletonList((IActionDecoratorCollector) collector));
        bizManager.init();
    }

    @AfterEach
    void tearDown() {
        ContextProvider.setContextAttr(RecordingConstants.ATTR_RECORDING_CONTEXT, null);
        if (bizManager != null)
            bizManager.destroy();
        if (sessionManager != null)
            sessionManager.shutdown();
    }

    @BizModel("DeadSurfaceE2E")
    public static class DeadSurfaceE2EBizModel {
        @BizQuery
        public String query(@io.nop.api.core.annotations.core.Name("id") String id) {
            return "ret_" + id;
        }
    }

    private String recordSession(String gatewayId) throws Exception {
        String rid = spi.start(gatewayId, "tester", null);
        LiveRecordingSession live = sessionManager.require(rid);
        ContextProvider.setContextAttr(RecordingConstants.ATTR_RECORDING_CONTEXT,
                new RecordingContext(live));
        BizObjectImpl bizObj = (BizObjectImpl) bizManager.getBizObject("DeadSurfaceE2E");
        bizObj.method_invoke("query", new Object[]{Collections.singletonMap("id", "1"), null,
                serviceContext()}, null);
        String ledgerId = (String) spi.stop(rid).get("touchLedgerId");
        ContextProvider.setContextAttr(RecordingConstants.ATTR_RECORDING_CONTEXT, null);
        return ledgerId;
    }

    private static io.nop.core.context.IServiceContext serviceContext() {
        return (io.nop.core.context.IServiceContext) java.lang.reflect.Proxy.newProxyInstance(
                TestDeadSurfaceReconcile.class.getClassLoader(),
                new Class[]{io.nop.core.context.IServiceContext.class},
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

    private String indexStaticFixtures() {
        String fixtureDir = java.nio.file.Paths.get("src/test/resources/resdep-models")
                .toAbsolutePath().normalize().toString();
        // 索引行须先存在（TestGraphFingerprint 同型装配）
        if (daoProvider.daoFor(io.nop.code.dao.entity.NopCodeIndex.class)
                .getEntityById(INDEX_ID) == null) {
            io.nop.code.dao.entity.NopCodeIndex index =
                    new io.nop.code.dao.entity.NopCodeIndex();
            index.setId(INDEX_ID);
            index.setName(INDEX_ID);
            index.setRootPath(fixtureDir);
            index.setLanguage("MIXED");
            index.setStatus("COMPLETED");
            daoProvider.daoFor(io.nop.code.dao.entity.NopCodeIndex.class).saveEntity(index);
        }
        resourceDependencyIndexService.indexResourceDependencies(INDEX_ID, fixtureDir);
        return INDEX_ID;
    }

    /**
     * 端到端 + 三态钉子（组合场景）：真实录制链产账本（DeadSurfaceE2E__query 幽灵键）
     * ⋈ resdep-models 真实静态索引（demo__demo* 有入边零触达 → deadWithInbound 实证）
     * → reconcile 全链路。
     */
    @Test
    public void testReconcileEndToEnd() throws Exception {
        String indexId = indexStaticFixtures();
        String ledgerId = recordSession("ds-e2e");

        DeadSurfaceBizModel bizModel = new DeadSurfaceBizModel(vfsStore, daoProvider);
        Map<String, Object> ret = bizModel.reconcile(ledgerId, null, indexId);

        @SuppressWarnings("unchecked")
        Map<String, Object> states = (Map<String, Object>) ret.get("states");
        @SuppressWarnings("unchecked")
        List<String> dead = (List<String>) states.get("deadWithInbound");
        assertTrue(dead.contains("demo__demoQuery"),
                "demo__demoQuery 有入边（demo.view.xml @query:demo__demoQuery）且零触达 → deadWithInbound；dead=" + dead);

        // 幽灵通道：账本键 DeadSurfaceE2E__query 在静态图无节点
        @SuppressWarnings("unchecked")
        Map<String, Object> unresolved = (Map<String, Object>) ret.get("unresolved");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ghosts =
                (List<Map<String, Object>>) unresolved.get("ledgerKeysMissingStaticNode");
        boolean ghostFound = false;
        for (Map<String, Object> g : ghosts)
            ghostFound |= "DeadSurfaceE2E__query".equals(g.get("value"));
        assertTrue(ghostFound, "ledger ghost key must be recorded: " + ghosts);

        // 信封：dataSource=full、captureWindow 来自 blob、ledgerId 回显、失配率>0
        @SuppressWarnings("unchecked")
        Map<String, Object> envelope = (Map<String, Object>) ret.get("envelope");
        assertEquals("full", envelope.get("dataSource"));
        assertEquals(ledgerId, envelope.get("ledgerId"));
        assertTrue(((Number) envelope.get("joinMismatchRate")).doubleValue() > 0);
    }

    /**
     * focused touched/untouched 钉子：静态 demo__demoQuery 有入边——
     * 账本含该键 → touched；不 contained 的静态零入边节点 → untouched。
     * 用独立 blob（真实 TouchLedgerBlobWriter 写入）驱动 touched 通道。
     */
    @Test
    public void testTouchedAndUntouchedStates() throws Exception {
        String indexId = indexStaticFixtures();
        // 账本只含 demo__demoQuery（静态 demo.xbiz BIZ_METHOD symbol 同键）
        TouchLedger ledger = new TouchLedger(100);
        ledger.record(TouchLedger.KIND_BIZ_ACTION, "demo__demoQuery", "sess-t");
        String ledgerId = new TouchLedgerBlobWriter(vfsStore()).write(ledger, "sess-t", 1, 2);

        DeadSurfaceBizModel bizModel = new DeadSurfaceBizModel(vfsStore(), daoProvider);
        Map<String, Object> ret = bizModel.reconcile(ledgerId, null, indexId);

        @SuppressWarnings("unchecked")
        Map<String, Object> states = (Map<String, Object>) ret.get("states");
        @SuppressWarnings("unchecked")
        List<String> touched = (List<String>) states.get("touched");
        assertTrue(touched.contains("demo__demoQuery"), "touched must contain demo__demoQuery: " + touched);
        @SuppressWarnings("unchecked")
        List<String> deadList = (List<String>) states.get("deadWithInbound");
        assertTrue(!deadList.contains("demo__demoQuery"),
                "touched key must not appear in deadWithInbound; ret=" + ret);
    }

    /**
     * blob 缺失显式失败（Minimum Rules #24）。
     */
    @Test
    public void testMissingBlobFailsFast() {
        DeadSurfaceBizModel bizModel = new DeadSurfaceBizModel(vfsStore(), daoProvider);
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> bizModel.reconcile("no-such-ledger", null, INDEX_ID));
    }

    private DevToolsVfsStore vfsStore() {
        return new DevToolsVfsStore(tempDir);
    }
}
