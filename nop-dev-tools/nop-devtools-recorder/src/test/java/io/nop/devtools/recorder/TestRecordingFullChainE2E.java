package io.nop.devtools.recorder;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.auth.IUserContext;
import io.nop.api.core.auth.IUserContextExtractor;
import io.nop.api.core.beans.graphql.GraphQLResponseBean;
import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.context.IContext;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.api.core.util.FutureHelper;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.lang.json.JsonTool;
import io.nop.dao.seq.ISequenceGenerator;
import io.nop.devtools.gateway.ws.DevToolsGatewayHandler;
import io.nop.devtools.gateway.ws.DevToolsGatewayRuntime;
import io.nop.devtools.recorder.export.RecordingBundleAssembler;
import io.nop.devtools.recorder.export.RecordingBundleData;
import io.nop.devtools.recorder.export.RecordingBundleExporter;
import io.nop.devtools.recorder.lineage.OrmLineageEntityMetaProvider;
import io.nop.devtools.recorder.replay.H2ReplaySequenceManager;
import io.nop.devtools.recorder.replay.PreservePkFixtureLoader;
import io.nop.devtools.recorder.replay.ReplayEngineAdapter;
import io.nop.devtools.recorder.replay.ReplayResult;
import io.nop.devtools.recorder.replay.RecordingBundlePlayer;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.engine.IGraphQLEngine;
import io.nop.graphql.core.ws.IWebSocketSession;
import io.nop.graphql.core.web.GraphQLWebService;
import io.nop.orm.IOrmSessionFactory;
import io.nop.orm.model.IColumnModel;
import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.utils.OrmModelHelper;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2598 Phase 5 端到端全链路闭环测试（Anti-Hollow 核心钉子）：
 * 真实 IoC 容器（recorder/gateway 开关开启）+ H2 + 真实 GraphQLWebService 管道
 * （多播 IGraphQLLogger）+ RecordingHttpServerFilter 入口帧 + 事务感知 ORM 收集 +
 * DaoMetrics SQL 轨迹 → WS 控制面 record.start/stop/export → RecordingBundle 目录
 * → 清空业务表 + 重置序列游标后 IRecordingBundlePlayer 零手改确定性回放。
 *
 * <p>诚实边界（captureGap/deferred 见 plan 2598 Phase 5 Status）：
 * WS 传输层（网络 socket）与前端 DevSession 合并未进入本测试——控制面协议由
 * nop-devtools-gateway 既有 47 项测试覆盖；本测试经 DevToolsGatewayHandler 直驱
 * 同一 handler 代码路径。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        testConfigFile = "classpath:nop-recorder-e2e-test.yaml")
class TestRecordingFullChainE2E extends JunitBaseTestCase {

    private static final String SEQ_NAME = "e2e.RecMaster@id";
    private static final String MASTER_ENTITY = "e2e.RecMaster";
    private static final String CHILD_ENTITY = "e2e.RecChild";

    @Inject
    IGraphQLEngine graphQLEngine;

    @Inject
    DataSource dataSource;

    @Inject
    IOrmSessionFactory ormSessionFactory;

    @Inject
    RecordingSessionManager sessionManager;

    @Inject
    RecordingGatewaySpi recordingGatewaySpi;

    @Inject
    ISequenceGenerator sequenceGenerator;

    @Inject
    io.nop.dao.txn.ITransactionTemplate transactionTemplate;

    @Inject
    io.nop.dao.jdbc.IJdbcTemplate jdbcTemplate;

    private E2EGraphQLWebService webService;
    private RecordingHttpServerFilter httpFilter;
    private FakeWsSession wsSession;
    private DevToolsGatewayHandler gatewayHandler;

    /** 当前录制的 recordingSessionId（FakeHttpContext 头引用）。 */
    private volatile String recordingSessionId;

    /** 当次测试独有的合法导出根（位于仓库 `_tmp/r01-e2e` 下，不进入默认导出根）。 */
    private File exportRoot;

    @BeforeEach
    void setUp() throws IOException {
        exportRoot = Files.createTempDirectory(recorderTempBase(), "run-").toFile();
        recordingGatewaySpi.setExportRootDir(exportRoot);

        webService = new E2EGraphQLWebService();
        httpFilter = new RecordingHttpServerFilter(sessionManager);

        // WS 控制面：真实 DevToolsGatewayHandler + 内存会话（网络传输层由 gateway 模块测试覆盖）
        DevToolsGatewayRuntime runtime = new DevToolsGatewayRuntime(
                E2E_IDENTITY_EXTRACTOR,
                (permission, context) -> true,
                60_000L, 256, 3_000L);
        runtime.setRecordingSpi(recordingGatewaySpi);
        wsSession = new FakeWsSession();
        gatewayHandler = new DevToolsGatewayHandler(runtime, wsSession);
    }

    @AfterEach
    void tearDown() {
        recordingSessionId = null;
        if (recordingGatewaySpi != null)
            recordingGatewaySpi.setExportRootDir(null);
        if (exportRoot != null) {
            deleteTree(exportRoot.toPath());
            exportRoot = null;
        }
    }

    // ==================== IoC 装配面（Phase 3 Deferred ③） ====================

    @Test
    void testIocAssembly_wiring() {
        // ① gateway runtime 从 IoC 发现 recorder SPI（Phase 5 补缺接线）
        DevToolsGatewayRuntime singleton = DevToolsGatewayRuntime.instance();
        assertNotNull(singleton, "gateway enabled=true 时 runtime 单例必须装配");
        assertTrue(singleton.recordingSpi() instanceof RecordingGatewaySpi,
                "runtime 必须从 IoC 自动发现 RecordingGatewaySpi, got: "
                        + (singleton.recordingSpi() == null ? "null" : singleton.recordingSpi().getClass()));

        // ② dao-defaults 装饰链被 recorder 覆盖
        Object chain = BeanContainer.instance().getBean("nopDaoMetricsChain");
        assertTrue(chain instanceof RecordingDaoMetricsWrapper,
                "nopDaoMetricsChain 必须被 RecordingDaoMetricsWrapper 覆盖, got: " + chain);

        // ③ orm-defaults collect-beans 收集录制拦截器
        Object collector = BeanContainer.instance().getBean("nopRecordingOrmCollector");
        assertTrue(collector instanceof RecordingOrmCollector);

        // ④ 导出器装配：SPI 持有真实 exporter（Phase 5 beans 接线）
        Object exporterBean = BeanContainer.instance().getBean("nopRecordingBundleExporter");
        assertTrue(exporterBean instanceof RecordingBundleExporter,
                "RecordingGatewaySpi 必须装配 IRecordingBundleExporter");
        Object metaProvider = BeanContainer.instance().getBean("nopRecordingLineageMetaProvider");
        assertTrue(metaProvider instanceof OrmLineageEntityMetaProvider);

        // ⑤ 元数据适配器真实解析 orm 元模型
        OrmLineageEntityMetaProvider provider = (OrmLineageEntityMetaProvider) metaProvider;
        assertNotNull(provider.meta(MASTER_ENTITY), "orm 元模型必须可解析为血缘视图");
        assertEquals(1, provider.meta(MASTER_ENTITY).pkColumns().size());
    }

    // ==================== 全链路闭环 ====================

    @Test
    void testFullChain_recordExportReplay() throws Exception {
        // 0. 序列种子 + 预置业务行（录制起点既有数据，id=200；验证 preserve-pk 与序列游标推进）
        seedSequenceRow(100L);
        seedPresetMasterRow(200L, "preset-1");

        // 1. WS attach + record.start
        gatewayHandler.onMessage("{\"id\":\"a1\",\"method\":\"session.attach\",\"params\":{"
                + "\"sessionId\":\"ws-e2e\",\"permissions\":[\"devtools:debug\",\"devtools:record\"],"
                + "\"token\":\"recorder-user\"}}");
        Map<String, Object> attachResult = resultPayload(wsSession);
        assertTrue(((List<?>) attachResult.get("capabilities")).contains("recording.v1"),
                "attach 必须协商出 recording.v1 能力");

        gatewayHandler.onMessage("{\"id\":\"a2\",\"method\":\"record.start\",\"params\":{\"label\":\"e2e\"}}");
        Map<String, Object> startResult = resultPayload(wsSession);
        recordingSessionId = String.valueOf(startResult.get("recordingSessionId"));
        assertNotNull(recordingSessionId);

        // 2. 多步骤业务请求（真实 GraphQLWebService 管道 + HTTP filter 入口帧）
        // 步骤 0：读取预置主表行（产生非会话新建行的 Before-Image → preserve-pk 夹具）
        executeRecordedStep("/graphql", Map.of("id", 200L),
                "query($id:Long){ RecMaster__get(id:$id){ id name } }");

        // 步骤 1：插入主表（序列生成 PK）
        long masterId = executeRecordedStep("/graphql", Map.of("name", "m-1"),
                "mutation($name:String){ RecMaster__save(data:{name:$name}){ id name } }");
        assertTrue(masterId >= 100L, "序列生成的主键必须来自 nop_sys_sequence 游标, got " + masterId);

        // 步骤 2：用步骤 1 生成的 PK 插入子表
        executeRecordedStep("/graphql", Map.of("sid", "c-1", "masterId", masterId, "note", "n-1"),
                "mutation($sid:String,$masterId:Long,$note:String)"
                        + "{ RecChild__save(data:{sid:$sid,masterId:$masterId,note:$note}){ sid masterId note } }");

        // 步骤 3：读取主表（产生 Before-Image readSet）
        executeRecordedStep("/graphql", Map.of("id", masterId),
                "query($id:Long){ RecMaster__get(id:$id){ id name } }");

        // 步骤 4：修改子表
        executeRecordedStep("/graphql", Map.of("sid", "c-1", "note", "n-2"),
                "mutation($sid:String,$note:String){ RecChild__update(data:{sid:$sid,note:$note})"
                        + "{ sid note } }");

        // 3. 录制条目断言：载荷 / ORM 前后镜像 / SQL 轨迹 / serverSeq 单调
        LiveRecordingSession session = sessionManager.require(recordingSessionId);
        List<Map<String, Object>> entries = session.entriesSnapshot();

        List<Map<String, Object>> graphqlResults = filterKind(entries, "graphql-result");
        assertTrue(graphqlResults.size() >= 5, "每次请求都应有 graphql-result 完成语条目, got "
                + graphqlResults.size());
        for (Map<String, Object> entry : graphqlResults) {
            assertNotNull(entry.get("requestQuery"), "requestQuery 载荷必须被捕获");
            assertNotNull(entry.get("responseBody"), "responseBody 载荷必须被捕获");
        }
        assertTrue(graphqlResults.stream().anyMatch(e -> e.get("requestVariables") != null),
                "requestVariables 载荷必须被捕获");

        List<Map<String, Object>> ormChanges = filterKind(entries, "orm-change");
        assertTrue(ormChanges.stream().anyMatch(e -> MASTER_ENTITY.equals(e.get("entity"))
                && "insert".equals(e.get("op"))), "主表 insert 必须被事务提交感知收集");
        assertTrue(ormChanges.stream().anyMatch(e -> CHILD_ENTITY.equals(e.get("entity"))
                && "update".equals(e.get("op"))), "子表 update 必须被收集");
        for (Map<String, Object> change : ormChanges) {
            if (MASTER_ENTITY.equals(change.get("entity")) && "insert".equals(change.get("op"))) {
                assertNotNull(change.get("afterImage"), "After-Image 必须被捕获（Phase 5 补齐）");
                assertEquals(masterId, ((Number) ((Map<?, ?>) change.get("afterImage")).get("id")).longValue());
            }
        }

        boolean masterBeforeImage = entries.stream()
                .filter(e -> MASTER_ENTITY.equals(e.get("entity")))
                .anyMatch(e -> e.get("beforeImage") != null);
        assertTrue(masterBeforeImage, "读取主表必须产生 Before-Image（orm-read / orm-change）");

        long lastSeq = 0;
        for (Map<String, Object> entry : entries) {
            if (entry.get("serverSeq") instanceof Number number) {
                assertTrue(number.longValue() > lastSeq, "serverSeq 必须会话内单调递增");
                lastSeq = number.longValue();
            }
        }

        // FT1.1 接线验证：服务边界 span 被真实归集进 SpanCorrelator（非仅类型存在）
        io.nop.devtools.gateway.ws.DevToolsGatewayRuntime rt = io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.instance();
        assertNotNull(rt, "E2E 装配面必须有 gateway runtime 单例");
        Map<String, Object> spansPayload = rt.spanCorrelator().query("it-e2e", 50);
        java.util.List<Map<String, Object>> spans =
                (java.util.List<Map<String, Object>>) spansPayload.get("spans");
        assertTrue(spans != null && !spans.isEmpty(),
                "录制流量必须自动归集服务边界 span, got " + spansPayload);
        boolean spanWithService = spans.stream().anyMatch(sp -> "graphql".equals(sp.get("service")));
        assertTrue(spanWithService, "span 必须携带 service 标识");
        assertTrue(spans.stream().allMatch(sp -> "it-e2e".equals(sp.get("interactionId"))),
                "span 必须按 interactionId 归集");
        assertEquals(0, ((Number) spansPayload.get("droppedSpanCount")).intValue(),
                "未超限时不得丢弃 span");

        // 4. record.stop → record.export（dir 形态）
        gatewayHandler.onMessage("{\"id\":\"a3\",\"method\":\"record.stop\",\"params\":{"
                + "\"recordingSessionId\":\"" + recordingSessionId + "\"}}");
        Map<String, Object> stopResult = resultPayload(wsSession);
        assertEquals("SEALED", stopResult.get("state"));

        File requestedBundleDir = new File(exportRoot, recordingSessionId);
        gatewayHandler.onMessage("{\"id\":\"a4\",\"method\":\"record.export\",\"params\":{"
                + "\"recordingSessionId\":\"" + recordingSessionId + "\","
                + "\"options\":{\"format\":\"bundle-dir-ref\",\"bundleDir\":\"" + requestedBundleDir.getPath().replace('\\', '/')
                + "\"}}}");
        Map<String, Object> exportResult = resultPayload(wsSession);
        assertEquals("bundle-dir-ref", exportResult.get("format"));
        File bundleDir = new File(requireBundleInsideExportRoot(
                String.valueOf(exportResult.get("bundleDirRef"))));
        assertTrue(new File(bundleDir, "manifest.json5").isFile(), "manifest.json5 必须存在");
        assertTrue(new File(bundleDir, "vars-lineage.json5").isFile());

        // FT3.4（plan 2605）：序列表（再生性状态）不得进入期望/夹具层
        assertTrue(!readFileTree(new File(bundleDir, "backend/expected")).contains("nop_sys_sequence"),
                "序列表不得进入期望层");
        assertTrue(!readFileTree(new File(bundleDir, "backend/fixture")).contains("nop_sys_sequence"),
                "序列表不得进入夹具层");
        assertTrue(new File(bundleDir, "backend/steps").isDirectory(), "backend/steps 必须存在");
        File[] stepFiles = new File(bundleDir, "backend/steps").listFiles();
        assertNotNull(stepFiles);
        assertTrue(stepFiles.length >= 10, "每步应有 request+response 两个文件");
        assertTrue(new File(bundleDir, "backend/expected/tables").isDirectory(), "expected CSV 目录必须存在");

        // 血缘：主表 PK 必须成为 producer 变量，步骤 2 请求被变量化
        String lineageText = Files.readString(new File(bundleDir, "vars-lineage.json5").toPath());
        assertTrue(lineageText.contains("\"id\""), "vars-lineage 必须包含主表 PK producer");
        String step3Text = Files.readString(new File(bundleDir, "backend/steps/003__graphql.request.json5").toPath());
        assertTrue(step3Text.contains("@var:"), "后续步骤请求必须被血缘变量化: " + step3Text);

        // checksums 结构校验
        Map<String, Object> manifest = (Map<String, Object>) JsonTool.parseNonStrict(
                Files.readString(new File(bundleDir, "manifest.json5").toPath()));
        Map<String, Object> checksums = (Map<String, Object>) manifest.get("checksums");
        assertNotNull(checksums);
        for (Map.Entry<String, Object> entry : checksums.entrySet()) {
            File file = new File(bundleDir, String.valueOf(entry.getKey()));
            assertTrue(file.isFile(), "checksum 引用文件必须存在: " + entry.getKey());
        }
        assertEquals(Boolean.TRUE, ((Map<?, ?>) manifest.get("layers")).get("backendFixture"),
                "存在 readSet 时必须产出 backendFixture 层");

        // 5. 独立 H2 确定性回放：清空业务表 + 序列游标回拨（模拟全新数据库，仅保留 nop_sys_sequence 种子行）
        resetForReplay(masterId);

        RecordingBundlePlayer player = new RecordingBundlePlayer(
                new PreservePkFixtureLoader(new OrmLineageEntityMetaProvider(ormSessionFactory)),
                this::jdbcInsertRow,
                new H2ReplaySequenceManager(dataSource, () -> ((io.nop.sys.dao.seq.SysSequenceGenerator)
                        sequenceGenerator).clearCache()),
                this::readEntityRows,
                new ReplayEngineAdapter(graphQLEngine, null))
                .sequenceNameResolver(this::seqNameFor);
        ReplayResult replayResult = player.replay(bundleDir);

        // 6. 回放断言：每步响应匹配、血缘变量还原、表内容一致、序列游标不撞预置 PK
        assertEquals(5, replayResult.stepResults().size(), "全部步骤必须回放: "
                + JsonTool.serialize(replayResult.stepResults(), true));
        for (Map<String, Object> stepResult : replayResult.stepResults())
            assertEquals(Boolean.TRUE, stepResult.get("matched"), "步骤必须匹配: " + stepResult);

        // 回放再生主键：与录制期 masterId 无需相等（确定性回放重生成），但子表外键必须动态回填对齐
        long replayMasterId = scalarLong("SELECT id FROM e2e_rec_master WHERE name='m-1'");
        assertTrue(replayResult.extractedVars().containsValue(replayMasterId),
                "血缘变量必须还原出回放再生主键, got " + replayResult.extractedVars());

        assertEquals(2L, countRows("e2e_rec_master"), "回放后主表 = 预置行(200) + 回放新建行");
        assertEquals(1L, countRows("e2e_rec_child"), "回放后子表必须恰好一行");
        assertEquals(200L, scalarLong("SELECT id FROM e2e_rec_master WHERE name='preset-1'"),
                "预置行 PK/内容必须 preserve-pk 原样恢复");
        assertEquals("c-1", scalarString("SELECT sid FROM e2e_rec_child WHERE master_id=" + replayMasterId),
                "回放新建主表 PK 与子表外键必须动态对齐");
        assertEquals("n-2", scalarString("SELECT note FROM e2e_rec_child WHERE sid='c-1'"),
                "步骤 4 的 update 必须在回放后生效");

        // 序列游标不撞预置 PK：夹具预置行(200)装载后游标必须被推进越过 200
        long nextId = ((io.nop.sys.dao.seq.SysSequenceGenerator) sequenceGenerator)
                .generateLong(SEQ_NAME, false);
        assertTrue(nextId > 200, "回放后序列游标必须越过预置主键, next=" + nextId);

        // 7. 状态收口
        assertEquals("EXPORTED", session.state().name());
        assertNull(sessionManager.find(recordingSessionId),
                "EXPORTED 会话必须立即从 manager 会话表移除（T-4d）");
    }

    /**
     * FT1.1 Phase 2 端到端（plan 2603）：attach → intercept.register → 录制态发起请求
     * → before:handler continue → after:handler resolve(modify) → 断言录制条目
     * intercepted:true + manual-intercept-applied 落账 + correlate span 归集。
     * 控制面 runtime 为受控实例（织入层经 instance() 解析会话）；业务管道仍走真实
     * IoC 多播 IGraphQLLogger + OperationInvoker 链。
     */
    @Test
    void testInterceptWeave_modifyVerdictRecordedAndSpanCollected() throws Exception {
        seedSequenceRow(100L);
        seedPresetMasterRow(200L, "preset-intercept");

        io.nop.devtools.gateway.ws.DevToolsGatewayRuntime previous =
                io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.instance();
        io.nop.devtools.gateway.ws.DevToolsGatewayRuntime runtime =
                new io.nop.devtools.gateway.ws.DevToolsGatewayRuntime(
                        E2E_IDENTITY_EXTRACTOR,
                        (permission, context) -> true, 60_000L, 256, 5_000L);
        runtime.setRecordingSpi(recordingGatewaySpi);
        io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.installSingleton(runtime);
        try {
            DevToolsGatewayHandler itHandler = new DevToolsGatewayHandler(runtime, wsSession);
            itHandler.onMessage("{\"id\":\"b1\",\"method\":\"session.attach\",\"params\":{"
                    + "\"sessionId\":\"ws-intercept\",\"permissions\":[\"devtools:debug\","
                    + "\"devtools:record\",\"devtools:intercept-write\"],\"token\":\"recorder-user\"}}");
            itHandler.onMessage("{\"id\":\"b2\",\"method\":\"record.start\",\"params\":{\"label\":\"it\"}}");
            recordingSessionId = String.valueOf(resultPayload(wsSession).get("recordingSessionId"));

            runtime.interceptRegistry().register("graphql", Map.of());


            String requestId = "req-it-" + System.nanoTime();
            AtomicBoolean bizOk = new AtomicBoolean(false);
            Thread driver = new Thread(() -> {
                ContextProvider.getOrCreateContext().setUserId("recorder-user");
                executeRecordedStepWithKeys("/graphql", Map.of("id", 200L),
                        "query($id:Long){ RecMaster__get(id:$id){ id name } }",
                        "it-intercept", requestId);
                bizOk.set(true);
            });
            driver.start();

            // before:handler（操作起点，只读）→ continue
            awaitWsFrame(requestId + ":before:handler");
            itHandler.onMessage("{\"id\":\"b3\",\"method\":\"intercept.resolve\",\"params\":{"
                    + "\"eventId\":\"" + requestId + ":before:handler\",\"action\":\"continue\"}}");

            // after:handler → modify（patch 落在录制观测面载荷）
            awaitWsFrame(requestId + ":after:handler");
            itHandler.onMessage("{\"id\":\"b4\",\"method\":\"intercept.resolve\",\"params\":{"
                    + "\"eventId\":\"" + requestId + ":after:handler\",\"action\":\"modify\","
                    + "\"patch\":[{\"op\":\"replace\",\"path\":\"code\",\"value\":\"IT-PATCHED\"}]}}");

            driver.join(30_000);
            assertTrue(bizOk.get(), "拦截裁决不得阻断业务请求（故障隔离红线）");

            LiveRecordingSession session = sessionManager.require(recordingSessionId);
            List<Map<String, Object>> entries = session.entriesSnapshot();

            Map<String, Object> graphqlResult = filterKind(entries, "graphql-result").stream()
                    .filter(e -> requestId.equals(e.get("requestId"))
                            || "it-intercept".equals(e.get("interactionId")))
                    .findFirst().orElse(null);
            assertNotNull(graphqlResult, "拦截请求的 graphql-result 条目必须存在");
            assertEquals(Boolean.TRUE, graphqlResult.get("intercepted"), "modify 裁决后条目必须标 intercepted");

            Map<String, Object> applied = filterKind(entries, "manual-intercept-applied").stream()
                    .findFirst().orElse(null);
            assertNotNull(applied, "MODIFIED 裁决必须落 manual-intercept-applied 条目");
            assertEquals("MODIFIED", applied.get("outcome"));
            assertEquals("graphql", applied.get("service"));

            // operation-start before 帧也应有 intercepted 标记
            assertTrue(filterKind(entries, "operation-start").stream()
                            .anyMatch(e -> Boolean.TRUE.equals(e.get("intercepted"))),
                    "before 帧裁决完成后 operation-start 应标 intercepted");

            Map<String, Object> spansPayload = runtime.spanCorrelator().query("it-intercept", 50);
            java.util.List<Map<String, Object>> spans =
                    (java.util.List<Map<String, Object>>) spansPayload.get("spans");
            assertTrue(spans != null && !spans.isEmpty(), "拦截请求的 span 必须归集");
            assertEquals(0, ((Number) spansPayload.get("droppedSpanCount")).intValue());

            itHandler.onMessage("{\"id\":\"b5\",\"method\":\"record.stop\",\"params\":{"
                    + "\"recordingSessionId\":\"" + recordingSessionId + "\"}}");
        } finally {
            io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.installSingleton(previous);
            recordingSessionId = null;
            runtime.shutdown();
        }
    }

    /**
     * FT2.3（plan 2604）Proof：/px/* 代理调用录制 → 导出 rpc-proxy 步骤（含请求体与
     * 分派目标）→ H2 回放经 IRpcServiceInvoker（真实 biz service 执行）分派成功且响应匹配。
     */
    @Test
    void testRpcProxyRecordReplay() throws Exception {
        seedPresetMasterRow(300L, "preset-px");

        gatewayHandler.onMessage("{\"id\":\"c1\",\"method\":\"session.attach\",\"params\":{"
                + "\"sessionId\":\"ws-px\",\"permissions\":[\"devtools:debug\",\"devtools:record\"],"
                + "\"token\":\"recorder-user\"}}");
        gatewayHandler.onMessage("{\"id\":\"c2\",\"method\":\"record.start\",\"params\":{\"label\":\"px\"}}");
        recordingSessionId = String.valueOf(resultPayload(wsSession).get("recordingSessionId"));

        Map<String, Object> proxyResponse = executeRecordedProxyStep(
                "/px/test-svc/RecMaster__get", Map.of("id", 300L));
        assertTrue(proxyResponse != null && proxyResponse.containsKey("RecMaster__get"),
                "runProxy 必须返回真实业务结果, got " + proxyResponse);

        gatewayHandler.onMessage("{\"id\":\"c3\",\"method\":\"record.stop\",\"params\":{"
                + "\"recordingSessionId\":\"" + recordingSessionId + "\"}}");
        LiveRecordingSession exportedSession = sessionManager.require(recordingSessionId);
        gatewayHandler.onMessage("{\"id\":\"c4\",\"method\":\"record.export\",\"params\":{"
                + "\"recordingSessionId\":\"" + recordingSessionId + "\"}}");
        String bundleDir = requireBundleInsideExportRoot(
                String.valueOf(resultPayload(wsSession).get("bundleDirRef")));

        // 导出断言：rpc-proxy 协议步骤 + 请求体 + 分派目标
        RecordingBundleData bundleData = new RecordingBundleAssembler()
                .assemble(exportedSession, null);
        assertEquals("EXPORTED", exportedSession.state().name());
        assertNull(sessionManager.find(recordingSessionId),
                "EXPORTED 会话必须立即从 manager 会话表移除（T-4d）");
        assertEquals(1, bundleData.steps().size());
        var step = bundleData.steps().get(0);
        assertEquals("rpc-proxy", step.protocol(), "/px/ 路径必须归类 rpc-proxy");
        assertEquals("test-svc", step.request().get("serviceName"), "分派目标必须从路径解析");
        assertEquals("RecMaster__get", step.request().get("serviceMethod"));
        assertEquals(Map.of("id", 300L), step.request().get("data"), "代理请求体必须被捕获（脱敏面）");

        // 模拟全新库后回放：rpc-proxy 步骤经 IRpcServiceInvoker 分派（真实引擎 + 真实 H2）
        try (java.sql.Connection conn = dataSource.getConnection()) {
            execUpdate(conn, "DELETE FROM e2e_rec_master");
        }
        RecordingBundlePlayer player = new RecordingBundlePlayer(
                new PreservePkFixtureLoader(new OrmLineageEntityMetaProvider(ormSessionFactory)),
                this::jdbcInsertRow,
                new H2ReplaySequenceManager(dataSource, () -> ((io.nop.sys.dao.seq.SysSequenceGenerator)
                        sequenceGenerator).clearCache()),
                this::readEntityRows,
                new ReplayEngineAdapter(graphQLEngine,
                        (io.nop.api.core.rpc.IRpcServiceInvoker) BeanContainer.instance()
                                .getBean("nopProxyRpcServiceInvoker")))
                .sequenceNameResolver(this::seqNameFor);
        ReplayResult replayResult = player.replay(new java.io.File(bundleDir));

        assertEquals(1, replayResult.stepResults().size(), "rpc-proxy 步骤必须回放: "
                + JsonTool.serialize(replayResult.stepResults(), true));
        assertEquals(Boolean.TRUE, replayResult.stepResults().get(0).get("matched"),
                "回放响应必须与录制模板匹配");
        replayResult.captureGaps().forEach(g ->
                org.junit.jupiter.api.Assertions.assertNotEquals("http-raw-step", g.get("kind"),
                        "rpc-proxy 步骤不得落入 http-raw 拒绝 gap"));
        assertEquals(300L, scalarLong("SELECT id FROM e2e_rec_master WHERE name='preset-px'"),
                "回放后夹具行 preserve-pk 恢复");
    }

    /**
     * FT3.6（plan 2605）：裸 JDBC 联动——纯 JDBC 请求流中 raw-jdbc-write/read captureGap
     * 必须在真实导出条目中出现且携带 requestId/tableHint 归属字段。
     */
    @Test
    void testRawJdbcGapsCarryAttribution() throws Exception {
        seedPresetMasterRow(500L, "preset-jdbc");
        startRecording("ws-jdbc", "j");
        runRecordedTxnScript(() -> {
            // 经 nop-dao JDBC 模板（DaoMetrics 链路挂接面）直写/直读——不经 ORM
            jdbcTemplate.executeUpdate(new io.nop.core.lang.sql.SQL(
                    "insert into e2e_rec_master (id, name) values (501, 'jdbc-row')"));
            jdbcTemplate.executeQuery(new io.nop.core.lang.sql.SQL(
                    "select id, name from e2e_rec_master where id = 501"),
                    ds -> 0);
        });

        List<Map<String, Object>> entries = sessionManager.require(recordingSessionId).entriesSnapshot();
        List<Map<String, Object>> gaps = filterKind(entries, "capture-gap");
        boolean hasWrite = gaps.stream().anyMatch(g -> "raw-jdbc-write".equals(g.get("gap")));
        boolean hasRead = gaps.stream().anyMatch(g -> "raw-jdbc-read".equals(g.get("gap")));
        assertTrue(hasWrite, "裸 JDBC 写必须登记 raw-jdbc-write gap: " + entryKinds(entries));
        assertTrue(hasRead, "裸 JDBC 读必须登记 raw-jdbc-read gap");
        for (Map<String, Object> gap : gaps) {
            assertNotNull(gap.get("requestId"), "gap 必须携带 requestId 归属");
            // tableHint 键必须存在（纯文本 SQL 无 querySpace 注解时如实为 null——归属字段已扩）
            assertTrue(gap.containsKey("tableHint"), "gap 必须携带 tableHint 归属字段");
        }
    }

    // ==== plan 2605 FT3：事务边界矩阵 ====

    /** 组装 {query,variables} JSON body 后经真实 runGraphQL 管道执行。 */
    private io.nop.api.core.beans.graphql.GraphQLResponseBean executeMutation(String query,
                                                                              Map<String, Object> variables) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("variables", variables);
        return webService.execute(JsonTool.serialize(body, false));
    }

    private void startRecording(String wsId, String msgId) {
        gatewayHandler.onMessage("{\"id\":\"" + msgId + "a\",\"method\":\"session.attach\",\"params\":{"
                + "\"sessionId\":\"" + wsId + "\",\"permissions\":[\"devtools:debug\",\"devtools:record\"],"
                + "\"token\":\"recorder-user\"}}");
        gatewayHandler.onMessage("{\"id\":\"" + msgId + "b\",\"method\":\"record.start\",\"params\":{}}");
        recordingSessionId = String.valueOf(resultPayload(wsSession).get("recordingSessionId"));
    }

    private String stopAndExport() throws Exception {
        gatewayHandler.onMessage("{\"id\":\"z1\",\"method\":\"record.stop\",\"params\":{"
                + "\"recordingSessionId\":\"" + recordingSessionId + "\"}}");
        gatewayHandler.onMessage("{\"id\":\"z2\",\"method\":\"record.export\",\"params\":{"
                + "\"recordingSessionId\":\"" + recordingSessionId + "\"}}");
        return requireBundleInsideExportRoot(
                String.valueOf(resultPayload(wsSession).get("bundleDirRef")));
    }

    /** 在录制态下执行一段事务脚本（filter 附着 RecordingContext；脚本抛错按原样上抛）。 */
    private void runRecordedTxnScript(Runnable script) {
        FakeHttpContext httpCtx = new FakeHttpContext();
        httpCtx.requestPath = "/graphql";
        httpCtx.headers.put("nop-record-session", recordingSessionId);
        httpCtx.headers.put("nop-interaction-id", "it-txn");
        httpCtx.headers.put("nop-id", "req-txn-" + System.nanoTime());
        IContext threadCtx = ContextProvider.getOrCreateContext();
        threadCtx.setUserId("recorder-user");
        httpCtx.context = threadCtx;
        CompletionStage<Void> stage = httpFilter.filterAsync(httpCtx, () -> {
            try {
                script.run();
            } catch (RuntimeException e) {
                throw e;
            } catch (Throwable t) {
                throw io.nop.api.core.exceptions.NopException.adapt(t);
            }
            return CompletableFuture.completedFuture(null);
        });
        FutureHelper.syncGet(stage.toCompletableFuture());
    }

    /**
     * FT3.1（plan 2605）：REQUIRES_NEW 独立事务录制——内层提交产出 orm-change、
     * 外层回滚产出 orm-change-discarded，导出 expected 只含内层净效果，回放成功。
     */
    @Test
    void testRequiresNew_innerCommitsOuterRollsBack() throws Exception {
        seedPresetMasterRow(400L, "preset-txn");
        startRecording("ws-txn", "t");
        try {
            runRecordedTxnScript(() -> {
                transactionTemplate.runInTransaction(null,
                        io.nop.api.core.annotations.txn.TransactionPropagation.REQUIRED, outer -> {
                            executeMutation("mutation($name:String){ RecMaster__save(data:{name:$name}){ id name } }",
                                    Map.of("name", "outer-row"));
                            transactionTemplate.runInTransaction(null,
                                    io.nop.api.core.annotations.txn.TransactionPropagation.REQUIRES_NEW,
                                    inner -> executeMutation(
                                            "mutation($name:String){ RecMaster__save(data:{name:$name}){ id name } }",
                                            Map.of("name", "inner-row")));
                            throw new IllegalStateException("rollback-outer");
                        });
            });
            throw new AssertionError("外层事务脚本必须以回滚异常结束");
        } catch (RuntimeException expected) {
            // 外层回滚为本测试语义
        }

        List<Map<String, Object>> entries = sessionManager.require(recordingSessionId).entriesSnapshot();
        boolean innerCommitted = entries.stream().anyMatch(e -> "orm-change".equals(e.get("kind"))
                && String.valueOf(rowField(e, "afterImage", "name")).equals("inner-row"));
        boolean outerDiscarded = entries.stream().anyMatch(e -> "orm-change-discarded".equals(e.get("kind"))
                && String.valueOf(rowField(e, "afterImage", "name")).equals("outer-row"));
        assertTrue(innerCommitted, "内层 REQUIRES_NEW 提交必须产出 orm-change, kinds="
                + entryKinds(entries));
        assertTrue(outerDiscarded, "外层回滚必须产出 orm-change-discarded");

        String bundleDir = stopAndExport();
        // 期望层（backend/expected）= 净效果面：只含内层提交写入；回滚写入仅保留在
        // 因果图（causality）用于排障，不得进入 expected/tables
        String exported = readFileTree(new java.io.File(bundleDir, "backend/expected"));
        assertTrue(exported.contains("inner-row"), "导出 expected 必须只含内层净效果");
        assertTrue(!exported.contains("outer-row"), "外层回滚写入不得进入 expected");

        // 回放：清库后重放（expected 只含内层写入；分派按事务边界分组自动成立）
        try (java.sql.Connection conn = dataSource.getConnection()) {
            execUpdate(conn, "DELETE FROM e2e_rec_master");
        }
        RecordingBundlePlayer player = new RecordingBundlePlayer(
                new PreservePkFixtureLoader(new OrmLineageEntityMetaProvider(ormSessionFactory)),
                this::jdbcInsertRow,
                new H2ReplaySequenceManager(dataSource, () -> ((io.nop.sys.dao.seq.SysSequenceGenerator)
                        sequenceGenerator).clearCache()),
                this::readEntityRows,
                new ReplayEngineAdapter(graphQLEngine,
                        (io.nop.api.core.rpc.IRpcServiceInvoker) BeanContainer.instance()
                                .getBean("nopProxyRpcServiceInvoker")))
                .sequenceNameResolver(this::seqNameFor);
        ReplayResult replayResult = player.replay(new java.io.File(bundleDir));
        assertTrue(replayResult.stepResults().stream().allMatch(st -> Boolean.TRUE.equals(st.get("matched"))),
                "回放步骤必须匹配: " + JsonTool.serialize(replayResult.stepResults(), true));
        assertEquals("inner-row", scalarString("SELECT name FROM e2e_rec_master WHERE name='inner-row'"),
                "回放后内层净效果必须落库");
    }

    private static String readFileTree(java.io.File dir) throws java.io.IOException {
        StringBuilder sb = new StringBuilder();
        java.nio.file.Files.walk(dir.toPath()).filter(java.nio.file.Files::isRegularFile).forEach(f -> {
            try {
                sb.append(new String(java.nio.file.Files.readAllBytes(f),
                        java.nio.charset.StandardCharsets.UTF_8));
            } catch (java.io.IOException e) {
                throw io.nop.api.core.exceptions.NopException.adapt(e);
            }
        });
        return sb.toString();
    }

    private static Object rowField(Map<String, Object> entry, String imageKey, String field) {
        Object image = entry.get(imageKey);
        if (!(image instanceof Map<?, ?> map))
            return null;
        return map.get(field);
    }

    private static List<String> entryKinds(List<Map<String, Object>> entries) {
        return entries.stream().map(e -> String.valueOf(e.get("kind"))).distinct().toList();
    }

    /**
     * FT3.2（plan 2605）：事务回滚路径 E2E——回滚后 Before-Image 不入 expected/tables、
     * 失败帧与回滚标记保留在因果条目、expected CSV 反映净效果（无该事务写入）。
     */
    @Test
    void testTxnRollback_beforeImageNotInExpected() throws Exception {
        seedPresetMasterRow(410L, "preset-rb");
        startRecording("ws-rb", "r");
        try {
            runRecordedTxnScript(() -> {
                transactionTemplate.runInTransaction(null,
                        io.nop.api.core.annotations.txn.TransactionPropagation.REQUIRED, txn -> {
                            executeMutation("mutation($name:String){ RecMaster__save(data:{name:$name}){ id name } }",
                                    Map.of("name", "rollback-row"));
                            throw new IllegalStateException("boom");
                        });
            });
            throw new AssertionError("事务脚本必须以回滚异常结束");
        } catch (RuntimeException expected) {
            // 回滚为本测试语义
        }

        List<Map<String, Object>> entries = sessionManager.require(recordingSessionId).entriesSnapshot();
        assertTrue(entries.stream().anyMatch(e -> "orm-change-discarded".equals(e.get("kind"))
                && String.valueOf(rowField(e, "afterImage", "name")).equals("rollback-row")),
                "回滚写入必须产出 orm-change-discarded");
        assertTrue(entries.stream().noneMatch(e -> "orm-change".equals(e.get("kind"))
                && String.valueOf(rowField(e, "afterImage", "name")).equals("rollback-row")),
                "回滚写入不得产出 orm-change");
        // 失败帧保留：请求收尾 error 非空（API 失败帧在因果图内可排障）
        assertTrue(entries.stream().anyMatch(e -> "http-request-end".equals(e.get("kind"))
                && e.get("error") != null), "请求收尾必须保留失败标记");

        String bundleDir = stopAndExport();
        String exported = readFileTree(new java.io.File(bundleDir, "backend/expected"));
        assertTrue(!exported.contains("rollback-row"), "Before-Image/回滚写入不得进入 expected");
    }

    /** 经真实 HTTP filter + runProxy 管道执行一步 /px/ 代理调用，返回响应 data。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> executeRecordedProxyStep(String path, Map<String, Object> data) {
        FakeHttpContext httpCtx = new FakeHttpContext();
        httpCtx.requestPath = path;
        httpCtx.headers.put("nop-record-session", recordingSessionId);
        httpCtx.headers.put("nop-interaction-id", "it-e2e");
        httpCtx.headers.put("nop-id", "req-px-" + System.nanoTime());
        IContext threadCtx = ContextProvider.getOrCreateContext();
        threadCtx.setUserId("recorder-user");
        httpCtx.context = threadCtx;

        Map<String, Object>[] holder = new Map[1];
        CompletionStage<Void> stage = httpFilter.filterAsync(httpCtx, () -> {
            io.nop.api.core.beans.ApiRequest<Object> request = new io.nop.api.core.beans.ApiRequest<>();
            request.setData(new LinkedHashMap<>(data));
            io.nop.api.core.beans.ApiResponse<?> response = FutureHelper.syncGet(
                    webService.runProxyVisible("test-svc", "RecMaster__get", () -> request));
            holder[0] = response == null ? null : (Map<String, Object>) response.getData();
            return CompletableFuture.completedFuture(null);
        });
        FutureHelper.syncGet(stage.toCompletableFuture());
        return holder[0];
    }

    /** 等待 intercept.frame 出站（eventId 可预测：requestId + ":" + phase）。 */
    private void awaitWsFrame(String eventId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            for (String message : wsSession.outbound) {
                if (message.contains(eventId))
                    return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("intercept frame 未出站: " + eventId);
    }

    /**
     * FT4.5（plan 2606）全链路 Proof：attach → record.start → 后端录制 + 前端条目经
     * capture.upload(kind=session) 实时合并 → detach（宽限 GRACE）→ re-attach +
     * record.resume → 再录制 → stop → export（bundle 同时含后端 steps 与 frontend
     * source 条目）→ H2 回放绿。
     */
    @Test
    void testFrontendMergeGraceResumeFullChain() throws Exception {
        seedSequenceRow(100L);
        seedPresetMasterRow(600L, "preset-ft45");

        io.nop.devtools.gateway.ws.DevToolsGatewayRuntime previous =
                io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.instance();
        io.nop.devtools.gateway.ws.DevToolsGatewayRuntime runtime =
                new io.nop.devtools.gateway.ws.DevToolsGatewayRuntime(
                        E2E_IDENTITY_EXTRACTOR,
                        (permission, context) -> true, 60_000L, 256, 5_000L);
        runtime.setRecordingSpi(recordingGatewaySpi);
        io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.installSingleton(runtime);
        try {
            DevToolsGatewayHandler ftHandler = new DevToolsGatewayHandler(runtime, wsSession);
            ftHandler.onMessage("{\"id\":\"f1\",\"method\":\"session.attach\",\"params\":{"
                    + "\"sessionId\":\"ws-ft45\",\"permissions\":[\"devtools:debug\","
                    + "\"devtools:record\"],\"token\":\"recorder-user\"}}");
            ftHandler.onMessage("{\"id\":\"f2\",\"method\":\"record.start\",\"params\":{}}");
            recordingSessionId = String.valueOf(resultPayload(wsSession).get("recordingSessionId"));

            // ① 后端录制：一步真实业务（RecordingContext 因果键贯穿）
            executeRecordedStepWithKeys("/graphql", Map.of("id", 600L),
                    "query($id:Long){ RecMaster__get(id:$id){ id name } }",
                    "it-ft45", "req-ft45-" + System.nanoTime());

            // ② 前端条目实时上行合并（capture.upload kind=session）
            String clientJson = "[{\"kind\":\"client-action\",\"label\":\"click-save\","
                    + "\"interactionId\":\"it-ft45\"}]";
            String bytes = java.util.Base64.getEncoder()
                    .encodeToString(clientJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            ftHandler.onMessage("{\"id\":\"f3\",\"method\":\"capture.upload\",\"params\":{"
                    + "\"id\":\"cap-1\",\"kind\":\"session\",\"encoding\":\"base64\","
                    + "\"mime\":\"application/json\",\"bytes\":\"" + bytes + "\"}}");
            Map<String, Object> uploadResult = resultPayload(wsSession);
            assertEquals(1, ((Number) uploadResult.get("acceptedCount")).intValue(),
                    "前端条目必须实时合并");

            // ③ detach → 宽限（GRACE，非中止）
            runtime.dropSession("ws-ft45", "detached");
            assertEquals("GRACE",
                    sessionManager.require(recordingSessionId).state().name(),
                    "detach 后录制会话必须进入宽限");

            // ④ re-attach + record.resume → ACTIVE
            ftHandler.onMessage("{\"id\":\"f4\",\"method\":\"session.attach\",\"params\":{"
                    + "\"sessionId\":\"ws-ft45-2\",\"permissions\":[\"devtools:debug\","
                    + "\"devtools:record\"],\"token\":\"recorder-user\"}}");
            ftHandler.onMessage("{\"id\":\"f5\",\"method\":\"record.resume\",\"params\":{"
                    + "\"recordingSessionId\":\"" + recordingSessionId + "\"}}");
            assertEquals("ACTIVE", sessionManager.require(recordingSessionId).state().name(),
                    "宽限内 resume 必须恢复 ACTIVE");

            // ⑤ 再录制（后端一步 + 前端一条）
            executeRecordedStepWithKeys("/graphql", Map.of("id", 600L),
                    "query($id:Long){ RecMaster__get(id:$id){ id name } }",
                    "it-ft45", "req-ft45-2-" + System.nanoTime());
            String clientJson2 = "[{\"kind\":\"client-action\",\"label\":\"click-replay\"}]";
            String bytes2 = java.util.Base64.getEncoder()
                    .encodeToString(clientJson2.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            ftHandler.onMessage("{\"id\":\"f6\",\"method\":\"capture.upload\",\"params\":{"
                    + "\"id\":\"cap-2\",\"kind\":\"session\",\"encoding\":\"base64\","
                    + "\"mime\":\"application/json\",\"bytes\":\"" + bytes2 + "\"}}");

            // ⑥ stop → export
            ftHandler.onMessage("{\"id\":\"f7\",\"method\":\"record.stop\",\"params\":{"
                    + "\"recordingSessionId\":\"" + recordingSessionId + "\"}}");
            LiveRecordingSession exportedSession = sessionManager.require(recordingSessionId);
            File requestedBundleDir = new File(exportRoot, "frontend-" + recordingSessionId);
            ftHandler.onMessage("{\"id\":\"f8\",\"method\":\"record.export\",\"params\":{"
                    + "\"recordingSessionId\":\"" + recordingSessionId + "\",\"options\":{"
                    + "\"format\":\"bundle-dir-ref\",\"bundleDir\":\""
                    + requestedBundleDir.getPath().replace('\\', '/') + "\"}}}");
            String bundleDir = requireBundleInsideExportRoot(
                    String.valueOf(resultPayload(wsSession).get("bundleDirRef")));

            // 断言：bundle 同时含后端 steps 与 frontend source 条目（合并导出）
            RecordingBundleData bundleData = new RecordingBundleAssembler()
                    .assemble(exportedSession, null);
            assertEquals("EXPORTED", exportedSession.state().name());
            assertNull(sessionManager.find(recordingSessionId),
                    "EXPORTED 会话必须立即从 manager 会话表移除（T-4d）");
            assertTrue(bundleData.steps().size() >= 2, "后端步骤必须存在");
            String exported = readFileTree(new java.io.File(bundleDir));
            assertTrue(exported.contains("click-save") && exported.contains("click-replay"),
                    "前端条目必须进 bundle（实时合并）");

            // ⑦ H2 回放（后端步骤确定性重放）
            try (java.sql.Connection conn = dataSource.getConnection()) {
                execUpdate(conn, "DELETE FROM e2e_rec_master");
            }
            RecordingBundlePlayer player = new RecordingBundlePlayer(
                    new PreservePkFixtureLoader(new OrmLineageEntityMetaProvider(ormSessionFactory)),
                    this::jdbcInsertRow,
                    new H2ReplaySequenceManager(dataSource, () -> ((io.nop.sys.dao.seq.SysSequenceGenerator)
                            sequenceGenerator).clearCache()),
                    this::readEntityRows,
                    new ReplayEngineAdapter(graphQLEngine,
                            (io.nop.api.core.rpc.IRpcServiceInvoker) BeanContainer.instance()
                                    .getBean("nopProxyRpcServiceInvoker")))
                    .sequenceNameResolver(this::seqNameFor);
            ReplayResult replayResult = player.replay(new java.io.File(bundleDir));
            assertTrue(replayResult.stepResults().stream()
                    .allMatch(st -> Boolean.TRUE.equals(st.get("matched"))),
                    "后端步骤必须回放匹配: " + JsonTool.serialize(replayResult.stepResults(), true));
        } finally {
            io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.installSingleton(previous);
            recordingSessionId = null;
            runtime.shutdown();
        }
    }

    // ==================== 基础设施 ====================

    private static Path recorderTempBase() throws IOException {
        Path current = Paths.get("").toAbsolutePath();
        while (current != null && !Files.isDirectory(current.resolve("ai-dev")))
            current = current.getParent();
        if (current == null)
            throw new IOException("cannot locate repository root from " + Paths.get("").toAbsolutePath());
        Path base = current.resolve("_tmp/r01-e2e");
        Files.createDirectories(base);
        return base;
    }

    /** 所有合法导出都必须落在当次测试的合法根内；越界则立即失败。 */
    private String requireBundleInsideExportRoot(String bundleDirRef) throws IOException {
        File bundleDir = new File(bundleDirRef).getCanonicalFile();
        Path root = exportRoot.getCanonicalFile().toPath();
        assertTrue(bundleDir.toPath().startsWith(root),
                "bundleDir 必须位于当次测试导出根内: " + bundleDir + ", root=" + root);
        return bundleDir.getPath();
    }

    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root))
            return;
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 测试临时目录清理失败不改变用例结果。
                }
            });
        } catch (IOException ignored) {
            // 测试临时目录清理失败不改变用例结果。
        }
    }

    /** 经真实 HTTP filter + GraphQLWebService 管道执行一步业务请求，返回 save 场景的生成主键。 */
    private long executeRecordedStep(String path, Map<String, Object> variables, String query) {
        return executeRecordedStepWithKeys(path, variables, query, "it-e2e",
                "req-e2e-" + System.nanoTime());
    }

    /** 因果键显式版本（FT1.1 Phase 2 拦截 E2E 用：requestId 可预测 → eventId 可预测）。 */
    private long executeRecordedStepWithKeys(String path, Map<String, Object> variables, String query,
                                             String interactionId, String requestId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("variables", variables);

        FakeHttpContext httpCtx = new FakeHttpContext();
        httpCtx.requestPath = path;
        httpCtx.headers.put("nop-record-session", recordingSessionId);
        // FT1.1：交互级因果键贯穿（span 归集 key）
        httpCtx.headers.put("nop-interaction-id", interactionId);
        httpCtx.headers.put("nop-id", requestId);
        IContext threadCtx = ContextProvider.getOrCreateContext();
        // 归属核验：录制会话 owner 为 recorder-user，入口上下文必须同用户
        threadCtx.setUserId("recorder-user");
        httpCtx.context = threadCtx;

        long[] saveIdHolder = new long[1];
        CompletionStage<Void> stage = httpFilter.filterAsync(httpCtx, () -> {
            GraphQLResponseBean response = webService.execute(JsonTool.serialize(body, false));
            saveIdHolder[0] = saveId(response);
            return CompletableFuture.completedFuture(null);
        });
        FutureHelper.syncGet(stage.toCompletableFuture());
        return saveIdHolder[0];
    }

    /** 从 save 响应中提取生成主键（RecMaster__save / RecChild__save 通吃）。 */
    private long saveId(GraphQLResponseBean response) {
        if (response == null || response.getData() == null)
            return -1L;
        return findIdValue(response.getData());
    }

    private long findIdValue(Object node) {
        if (node instanceof Map<?, ?> map) {
            for (Object value : map.values()) {
                long id = findIdValue(value);
                if (id > 0)
                    return id;
            }
            Object id = map.get("id");
            if (id instanceof Number number)
                return number.longValue();
        }
        return -1L;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> resultPayload(FakeWsSession ws) {
        Map<String, Object> frame = JsonTool.parseMap(ws.lastMessage());
        Map<String, Object> result = (Map<String, Object>) frame.get("result");
        if (result == null)
            throw new IllegalStateException("WS 调用失败: " + ws.lastMessage());
        return result;
    }

    private List<Map<String, Object>> filterKind(List<Map<String, Object>> entries, String kind) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> entry : entries) {
            if (kind.equals(entry.get("kind")))
                out.add(entry);
        }
        return out;
    }

    private String seqNameFor(String entity, String pkColumn) {
        return MASTER_ENTITY.equals(entity) ? SEQ_NAME : null;
    }

    // ---------- replay 基础设施（真实 H2 + 真实引擎） ----------

    /** RowSink：真实 H2 JDBC preserve-pk 写入（同 PK 已存在则先删后插，幂等种子）。 */
    private void jdbcInsertRow(String entity, Map<String, Object> row) throws Exception {
        IEntityModel model = ormSessionFactory.getOrmModel().getEntityModel(entity);
        if (model == null)
            throw new IllegalStateException("unknown entity in fixture: " + entity);
        try (Connection conn = dataSource.getConnection()) {
            // 幂等：同 PK 行先删（nop_sys_sequence 等宿主自备行允许夹具覆盖）
            List<String> pkCols = new ArrayList<>();
            for (IColumnModel col : model.getPkColumns())
                pkCols.add(col.getName());
            if (!pkCols.isEmpty()) {
                StringBuilder delSql = new StringBuilder("DELETE FROM ").append(model.getTableName())
                        .append(" WHERE ");
                for (int i = 0; i < pkCols.size(); i++) {
                    if (i > 0)
                        delSql.append(" AND ");
                    delSql.append(pkCols.get(i)).append(" = ?");
                }
                try (PreparedStatement del = conn.prepareStatement(delSql.toString())) {
                    for (int i = 0; i < pkCols.size(); i++)
                        del.setObject(i + 1, row.get(pkCols.get(i)));
                    del.executeUpdate();
                }
            }

            StringBuilder sql = new StringBuilder("INSERT INTO ").append(model.getTableName()).append(" (");
            StringBuilder marks = new StringBuilder();
            List<Object> values = new ArrayList<>();
            for (Map.Entry<String, Object> entry : row.entrySet()) {
                if (entry.getValue() == null)
                    continue;
                IColumnModel col = columnByName(model, entry.getKey());
                if (col == null)
                    continue;
                if (!values.isEmpty()) {
                    sql.append(", ");
                    marks.append(", ");
                }
                sql.append(col.getCode());
                marks.append('?');
                values.add(entry.getValue());
            }
            sql.append(") VALUES (").append(marks).append(')');
            try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                for (int i = 0; i < values.size(); i++)
                    ps.setObject(i + 1, values.get(i));
                ps.executeUpdate();
            }
        }
    }

    private IColumnModel columnByName(IEntityModel model, String propName) {
        for (IColumnModel col : model.getColumns()) {
            if (col.getName().equalsIgnoreCase(propName))
                return col;
        }
        return null;
    }

    /** ExpectedTableReader：从真实 H2 读实体行（列名统一映射回 propName）。 */
    private List<Map<String, Object>> readEntityRows(String entity) {
        IEntityModel model = ormSessionFactory.getOrmModel().getEntityModel(entity);
        if (model == null)
            throw new IllegalStateException("unknown expected entity: " + entity);
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT * FROM " + model.getTableName())) {
            ResultSetMetaData meta = rs.getMetaData();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    String code = meta.getColumnLabel(i);
                    IColumnModel col = columnByCode(model, code);
                    String key = col != null ? col.getName() : code.toLowerCase();
                    Object value = rs.getObject(i);
                    if (value instanceof java.sql.Timestamp ts)
                        value = ts.toLocalDateTime();
                    row.put(key, value);
                }
                rows.add(row);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("read expected rows failed: " + entity, e);
        }
        return rows;
    }

    private IColumnModel columnByCode(IEntityModel model, String code) {
        for (IColumnModel col : model.getColumns()) {
            if (col.getCode().equalsIgnoreCase(code))
                return col;
        }
        return null;
    }

    /** 预置业务行（录制起点既有数据，id 显式指定）。 */
    private void seedPresetMasterRow(long id, String name) throws SQLException {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO e2e_rec_master (id, name) VALUES (?, ?)")) {
            ps.setLong(1, id);
            ps.setString(2, name);
            ps.executeUpdate();
        }
    }

    private void seedSequenceRow(long nextValue) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            execUpdate(conn, "MERGE INTO nop_sys_sequence (SEQ_NAME, IS_UUID, NEXT_VALUE, STEP_SIZE, "
                    + "DEL_FLAG, VERSION, CREATED_BY, CREATE_TIME, UPDATED_BY, UPDATE_TIME) KEY(SEQ_NAME) VALUES ('"
                    + SEQ_NAME + "', 0, " + nextValue + ", 1, 0, 0, 'e2e', CURRENT_TIMESTAMP, 'e2e', CURRENT_TIMESTAMP)");
        }
        clearSeqCache();
    }

    /** 模拟全新数据库：业务表清空、序列游标回拨（nop_sys_sequence 种子行保留为宿主自备数据）。 */
    private void resetForReplay(long masterId) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            execUpdate(conn, "DELETE FROM e2e_rec_child");
            execUpdate(conn, "DELETE FROM e2e_rec_master");
            // 序列游标回拨到 1：模拟全新库的错位游标，验证回放装载后推进越过预置 PK(200)
            execUpdate(conn, "UPDATE nop_sys_sequence SET NEXT_VALUE=1 WHERE SEQ_NAME='" + SEQ_NAME + "'");
        }
        clearSeqCache();
    }

    private void execUpdate(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private void clearSeqCache() {
        if (sequenceGenerator instanceof io.nop.sys.dao.seq.SysSequenceGenerator sysGen)
            sysGen.clearCache();
    }

    private long countRows(String table) throws SQLException {
        try (Connection conn = dataSource.getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private long scalarLong(String sql) throws SQLException {
        try (Connection conn = dataSource.getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private String scalarString(String sql) throws SQLException {
        try (Connection conn = dataSource.getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    // ==================== 测试桩 ====================

    /** 真实 GraphQLWebService 管道的进程内子类（无 HTTP 容器）。 */
    static class E2EGraphQLWebService extends GraphQLWebService {
        final Map<String, Object> headers = new LinkedHashMap<>();

        @Override
        protected Map<String, String> getParams() {
            return Map.of();
        }

        @Override
        protected Map<String, Object> getHeaders() {
            return headers;
        }

        /** 同步执行 graphql 请求体（走 runGraphQL 完整管道，含多播 logger）。 */
        public GraphQLResponseBean execute(String body) {
            return FutureHelper.syncGet(runGraphQL(body, (res, ctx) -> res));
        }

        /** FT2.3（plan 2604）：暴露 runProxy 供 /px/ 代理录制 Proof（走真实 runProxy 管道）。 */
        public CompletionStage<io.nop.api.core.beans.ApiResponse<?>> runProxyVisible(
                String serviceName, String serviceMethod,
                java.util.function.Supplier<io.nop.api.core.beans.ApiRequest<?>> requestBuilder) {
            return runProxy(serviceName, serviceMethod, requestBuilder, (res, ctx) -> res);
        }
    }

    static class FakeWsSession implements IWebSocketSession {
        public final List<String> outbound = new CopyOnWriteArrayList<>();

        @Override
        public synchronized void sendMessage(String text) {
            outbound.add(text);
            notifyAll();
        }

        @Override
        public void close(short code, String reason) {
        }

        @Override
        public boolean isClosed() {
            return false;
        }

        public String lastMessage() {
            return outbound.get(outbound.size() - 1);
        }
    }

    /**
     * plan 2646 Phase 5（T-4b）：attach 身份只来自 token 映射的 Authorization Bearer 头。
     */
    static final io.nop.api.core.auth.IUserContextExtractor E2E_IDENTITY_EXTRACTOR = headers -> {
        Object auth = headers.get("Authorization");
        String token = auth == null ? "" : String.valueOf(auth).substring("Bearer ".length());
        return new E2EUserContext(token.isEmpty() ? "recorder-user" : token);
    };

    static class E2EUserContext implements IUserContext {
        private final String userId;
        private final Map<String, Object> attrs = new LinkedHashMap<>();

        E2EUserContext(String userId) {
            this.userId = userId;
        }

        @Override
        public String getSessionId() {
            return "e2e-session";
        }

        @Override
        public String getTenantId() {
            return "";
        }

        @Override
        public String getLocale() {
            return "zh-CN";
        }

        @Override
        public String getTimeZone() {
            return "Asia/Shanghai";
        }

        @Override
        public String getUserId() {
            return userId;
        }

        @Override
        public String getDeptId() {
            return "";
        }

        @Override
        public String getDeptName() {
            return "";
        }

        @Override
        public String getUserName() {
            return userId;
        }

        @Override
        public String getOpenId() {
            return "";
        }

        @Override
        public String getNickName() {
            return userId;
        }

        @Override
        public String getPrimaryRole() {
            return null;
        }

        @Override
        public boolean isUserInRole(String roleId) {
            return false;
        }

        @Override
        public boolean isUserInAnyRole(java.util.Collection<String> roleIds) {
            return false;
        }

        @Override
        public java.util.Set<String> getRoles() {
            return java.util.Set.of();
        }

        @Override
        public void addRole(String roleId) {
        }

        @Override
        public void removeRole(String roleId) {
        }

        @Override
        public String getAccessToken() {
            return "";
        }

        @Override
        public String getRefreshToken() {
            return "";
        }

        @Override
        public void setAccessToken(String accessToken) {
        }

        @Override
        public void setRefreshToken(String refreshToken) {
        }

        @Override
        public long getLastAccessTime() {
            return System.currentTimeMillis();
        }

        @Override
        public void setLastAccessTime(long lastAccessTime) {
        }

        @Override
        public Map<String, Object> getAttrs() {
            return attrs;
        }

        @Override
        public Object getAttr(String name) {
            return attrs.get(name);
        }

        @Override
        public void setAttr(String name, Object value) {
            attrs.put(name, value);
        }

        @Override
        public boolean dirty() {
            return false;
        }

        @Override
        public void markDirty() {
        }

        @Override
        public void clearDirty() {
        }
    }
}
