/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.code.service.reconcile;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.exceptions.NopException;
import io.nop.biz.decorator.IActionDecoratorCollector;
import io.nop.biz.impl.BizObjectImpl;
import io.nop.biz.impl.BizObjectManager;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.context.IServiceContext;
import io.nop.dao.api.IDaoProvider;
import io.nop.devtools.gateway.store.DevToolsVfsStore;
import io.nop.devtools.recorder.LiveRecordingSession;
import io.nop.devtools.recorder.RecordingConstants;
import io.nop.devtools.recorder.RecordingContext;
import io.nop.devtools.recorder.RecordingGatewaySpi;
import io.nop.devtools.recorder.RecordingSessionManager;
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
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability-analysis-fusion WI6（Plan 2645）结构化 finding 端到端：真实录制链产
 * 账本 → DeadSurface.exportFinding → finding 元数据/诚实信封/payload 断言 + 序列化
 * round-trip。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestDeadSurfaceFinding extends JunitAutoTestCase {

    private static final String INDEX_ID = "test-dead-surface-finding";

    @Inject
    IDaoProvider daoProvider;

    @TempDir
    File tempDir;

    private RecordingSessionManager sessionManager;
    private RecordingGatewaySpi spi;
    private TouchLedgerStore ledgerStore;
    private BizObjectManager bizManager;
    private DevToolsVfsStore vfsStore;
    private DeadSurfaceBizModel bizModel;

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
        bizManager.setBizModelBeans(Collections.singletonList(new DeadSurfaceFindingE2EBizModel()));
        IActionDecoratorCollector collector = new TouchLedgerActionDecoratorCollector(ledgerStore);
        bizManager.setActionDecoratorCollectors(
                Collections.singletonList((IActionDecoratorCollector) collector));
        bizManager.init();

        bizModel = new DeadSurfaceBizModel(vfsStore, daoProvider);
    }

    @AfterEach
    void tearDown() {
        ContextProvider.setContextAttr(RecordingConstants.ATTR_RECORDING_CONTEXT, null);
        if (bizManager != null)
            bizManager.destroy();
        if (sessionManager != null)
            sessionManager.shutdown();
    }

    @BizModel("DeadSurfaceFindingE2E")
    public static class DeadSurfaceFindingE2EBizModel {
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
        BizObjectImpl bizObj = (BizObjectImpl) bizManager.getBizObject("DeadSurfaceFindingE2E");
        bizObj.method_invoke("query", new Object[]{Collections.singletonMap("id", "1"), null,
                serviceContext()}, null);
        String ledgerId = (String) spi.stop(rid).get("touchLedgerId");
        ContextProvider.setContextAttr(RecordingConstants.ATTR_RECORDING_CONTEXT, null);
        return ledgerId;
    }

    private static IServiceContext serviceContext() {
        return (IServiceContext) java.lang.reflect.Proxy.newProxyInstance(
                TestDeadSurfaceFinding.class.getClassLoader(),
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
     * 端到端（Minimum Rules #22）：真实录制链 → exportFinding → 元数据/信封/payload 断言
     * + 序列化 round-trip（Minimum Rules #23：与 reconcile 输出同源一致性）。
     */
    @Test
    public void testExportFindingEndToEnd() throws Exception {
        String indexId = indexStaticFixtures();
        String ledgerId = recordSession("finding-e2e");

        Map<String, Object> finding = bizModel.exportFinding(ledgerId, null, indexId);
        assertEquals("dead-surface-" + ledgerId + "#" + indexId, finding.get("findingId"));
        assertEquals("dead-surface-reconcile", finding.get("type"));
        assertEquals("nop-entropy/dead-surface", finding.get("producer"));
        assertNotNull(finding.get("createdAt"));

        @SuppressWarnings("unchecked")
        Map<String, Object> envelope = (Map<String, Object>) finding.get("envelope");
        assertEquals("full", envelope.get("dataSource"));
        assertEquals(ledgerId, envelope.get("ledgerId"));
        assertNotNull(envelope.get("captureWindowStartMs"));
        assertNotNull(envelope.get("captureWindowEndMs"));

        // payload 与 reconcile 输出同源一致（Minimum Rules #23：同一组装路径）
        Map<String, Object> reconcileRet = bizModel.reconcile(ledgerId, null, indexId);
        assertEquals(reconcileRet.get("states"), finding.get("payload") == null ? null
                : ((Map<String, Object>) finding.get("payload")).get("states"));

        // 序列化 round-trip
        String json = io.nop.core.lang.json.JsonTool.stringify(finding);
        Map<String, Object> parsed = (Map<String, Object>) io.nop.api.core.json.JSON.parse(json);
        assertEquals(finding.get("findingId"), parsed.get("findingId"));
        assertEquals("full", ((Map<String, Object>) parsed.get("envelope")).get("dataSource"));
    }

    /**
     * merge 后多会话 finding：merge blob 仍可产 finding（会话并集透传）。
     */
    @Test
    public void testFindingAfterMerge() throws Exception {
        String indexId = indexStaticFixtures();
        String ledgerId = recordSession("finding-merge");

        // 第二个 blob（手工写入不同键）模拟多会话 merge
        io.nop.devtools.recorder.ledger.TouchLedger extra =
                new io.nop.devtools.recorder.ledger.TouchLedger(100);
        extra.record(io.nop.devtools.recorder.ledger.TouchLedger.KIND_BIZ_ACTION, "Other__x", "sess-other");
        TouchLedgerBlobWriter writer = new TouchLedgerBlobWriter(vfsStore);
        String idB = writer.write(extra, "sess-other", 0, 1);

        String mergedId = new TouchLedgerBlobWriter(vfsStore).merge(ledgerId, idB);
        Map<String, Object> finding = bizModel.exportFinding(mergedId, null, indexId);
        assertNotNull(finding.get("findingId"));
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) finding.get("payload");
        @SuppressWarnings("unchecked")
        Map<String, Object> unresolved = (Map<String, Object>) payload.get("unresolved");
        @SuppressWarnings("unchecked")
        java.util.List<Map<String, Object>> ghosts =
                (java.util.List<Map<String, Object>>) unresolved.get("ledgerKeysMissingStaticNode");
        boolean hasOther = false, hasSelf = false;
        for (Map<String, Object> g : ghosts) {
            hasOther |= "Other__x".equals(g.get("value"));
            hasSelf |= "DeadSurfaceFindingE2E__query".equals(g.get("value"));
        }
        assertTrue(hasOther && hasSelf, "merged finding must union ghost keys from both blobs");
    }

    /**
     * 信封字段缺失显式失败（Plan 2645 review-3 校验）：人为剥除信封键后 exportFinding
     * 抛 NopException 而非产无信封 finding。
     */
    @Test
    public void testMissingBlobFailsFast() {
        org.junit.jupiter.api.Assertions.assertThrows(NopException.class,
                () -> bizModel.exportFinding("no-such-ledger", null, INDEX_ID));
    }

    /**
     * 信封字段缺失显式失败（Plan 2645 新增校验）：手写无信封键的 blob → exportFinding
     * 抛 ERR_CODE_FINDING_ENVELOPE_MISSING，不产无信封 finding。
     */
    @Test
    public void testMissingEnvelopeKeysFailFast() {
        String body = "{\"dataSource\":\"full\",\"entries\":[] }"; // 无 captureWindow 键
        String fakeId = "fake-no-envelope";
        try {
            java.lang.reflect.Method m = DevToolsVfsStore.class.getMethod("putContent",
                    String.class, String.class, byte[].class);
            m.invoke(vfsStore, TouchLedgerBlobWriter.VFS_TOUCH_LEDGER_DIR, fakeId + ".json",
                    body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        org.junit.jupiter.api.Assertions.assertThrows(NopException.class,
                () -> bizModel.exportFinding(fakeId, null, INDEX_ID));
    }

    private String indexStaticFixtures() {
        String fixtureDir = java.nio.file.Paths.get("src/test/resources/resdep-models")
                .toAbsolutePath().normalize().toString();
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
        return INDEX_ID;
    }
}
