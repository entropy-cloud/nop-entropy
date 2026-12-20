/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.code.service.reconcile;

import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.Description;
import io.nop.api.core.annotations.core.Locale;
import io.nop.api.core.annotations.core.Name;
import io.nop.api.core.annotations.core.Optional;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.api.core.exceptions.NopException;
import io.nop.devtools.gateway.store.DevToolsVfsStore;
import io.nop.code.service.NopCodeErrors;
import io.nop.devtools.recorder.NopRecorderErrors;
import io.nop.devtools.recorder.ledger.TouchLedgerBlobWriter;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static io.nop.code.service.NopCodeErrors.ERR_CODE_INDEX_AMBIGUOUS;

/**
 * 死面动态实证查询面（observability-analysis-fusion WI5，Plan 2644）：WI3 全量触达账本
 * （dataSource=full，绕过采样器）⋈ deep-analysis 静态图，输出三态——
 * <ul>
 *   <li>touched：静态节点在账本中有触达键；</li>
 *   <li>untouched：静态节点零触达且入边数为 0；</li>
 *   <li>deadWithInbound：静态节点零触达但入边数 &gt; 0（死方法/死模型动态实证）。</li>
 * </ul>
 * 名称对不上（账本幽灵 key / 静态不可解析名）如实落 unresolved 通道，不猜测。
 * 采样 trace 不参与（语义纪律：未见≠没发生，只有 dataSource=full 账本可作 untouched
 * 依据）。blob 缺失/解析失败显式抛错，不返回空结果冒充「无死面」。
 */
@Locale("zh-CN")
@BizModel("DevDeadSurface")
public class DeadSurfaceBizModel {

    private final DevToolsVfsStore store;
    private final io.nop.dao.api.IDaoProvider daoProvider;

    public DeadSurfaceBizModel() {
        this(null, null);
    }

    public DeadSurfaceBizModel(DevToolsVfsStore store, io.nop.dao.api.IDaoProvider daoProvider) {
        this.store = store;
        this.daoProvider = daoProvider;
    }

    private DevToolsVfsStore requireStore() {
        if (store != null)
            return store;
        io.nop.devtools.gateway.ws.DevToolsGatewayRuntime runtime =
                io.nop.devtools.gateway.ws.DevToolsGatewayRuntime.instance();
        if (runtime != null && runtime.store() != null)
            return runtime.store();
        return DevToolsVfsStore.forOverrideDirectory();
    }

    private io.nop.dao.api.IDaoProvider requireDaoProvider() {
        if (daoProvider != null)
            return daoProvider;
        return io.nop.dao.api.DaoProvider.instance();
    }

    /**
     * 三态 reconciliation。
     *
     * @param ledgerId  WI3 触达账本 blob 的内容寻址 id（必填）
     * @param sessionId 可选：只统计 sourceSessions 含该会话的触达
     * @param indexId   可选：静态索引 id；缺省时要求边表恰有一个 index（否则显式失败）
     */
    @BizQuery
    @Auth(roles = "admin")
    @Description("触达账本 ⋈ 静态图三态对拍（touched/untouched/deadWithInbound + unresolved + 信封）")
    public Map<String, Object> reconcile(
            @Name("ledgerId") @Description("触达账本 blob id") String ledgerId,
            @Name("sessionId") @Optional @Description("按来源录制会话过滤触达") String sessionId,
            @Name("indexId") @Optional @Description("静态依赖索引 id") String indexId) {
        return reconcileBody(ledgerId, sessionId, indexId);
    }

    /**
     * 结构化 finding 导出（observability-analysis-fusion WI6，Plan 2645）：三态 +
     * unresolved join 清单 + 诚实信封（captureWindow/dataSource/join 失配率）封装为
     * 可被 KMS 侧 analysis-finding 导入的结构化对象（本仓只产对象/序列化形态，
     * KMS 导入协议归 kms 仓 roadmap M3）。
     *
     * <p>findingId 确定性可复算：{@code dead-surface-<ledgerId>[#indexId]}；
     * 信封字段（captureWindow/dataSource）缺失显式抛错——不产无信封 finding。</p>
     */
    @BizQuery
    @Auth(roles = "admin")
    @Description("导出结构化 analysis finding（三态 + unresolved + 诚实信封）")
    public Map<String, Object> exportFinding(
            @Name("ledgerId") @Description("触达账本 blob id") String ledgerId,
            @Name("sessionId") @Optional @Description("按来源录制会话过滤触达") String sessionId,
            @Name("indexId") @Optional @Description("静态依赖索引 id") String indexId) {
        Map<String, Object> ret = reconcileBody(ledgerId, sessionId, indexId);

        @SuppressWarnings("unchecked")
        Map<String, Object> envelope = (Map<String, Object>) ret.get("envelope");
        for (String key : new String[]{"captureWindowStartMs", "captureWindowEndMs", "dataSource"}) {
            if (envelope.get(key) == null)
                throw new NopException(NopCodeErrors.ERR_CODE_FINDING_ENVELOPE_MISSING)
                        .param("field", key).param("ledgerId", ledgerId);
        }
        String findingId = indexId == null || indexId.isEmpty()
                ? "dead-surface-" + ledgerId
                : "dead-surface-" + ledgerId + "#" + indexId;
        Map<String, Object> finding = new LinkedHashMap<>();
        finding.put("findingId", findingId);
        finding.put("type", "dead-surface-reconcile");
        finding.put("createdAt", System.currentTimeMillis());
        finding.put("producer", "nop-entropy/dead-surface");
        finding.put("envelope", envelope);
        finding.put("payload", ret);
        return finding;
    }

    private Map<String, Object> reconcileBody(String ledgerId, String sessionId, String indexId) {
        Map<String, Object> blob = readBlob(ledgerId);
        DeadSurfaceStaticInventory inventory = DeadSurfaceStaticInventory.export(
                requireDaoProvider(), indexId);

        boolean filterBySession = sessionId != null && !sessionId.isEmpty();
        List<String> touched = new ArrayList<>();
        List<String> untouched = new ArrayList<>();
        List<String> deadWithInbound = new ArrayList<>();
        List<Map<String, Object>> ledgerGhosts = new ArrayList<>();

        Set<String> touchedBiz = new java.util.LinkedHashSet<>();
        Set<String> touchedModel = new java.util.LinkedHashSet<>();
        int matchedLedgerKeys = 0;
        int unresolvedLedgerKeys = 0;

        for (Map<String, Object> entry : entriesOf(blob, ledgerId)) {
            String kind = String.valueOf(entry.get("kind"));
            String touchKey = String.valueOf(entry.get("touchKey"));
            List<String> sessions = sessionsOf(entry);
            if (filterBySession && !sessions.contains(sessionId))
                continue;

            boolean isBiz = DeadSurfaceStaticInventory.KIND_BIZ_ACTION.equals(kind);
            boolean matched = isBiz ? inventory.bizActions().containsKey(touchKey)
                    : inventory.modelResources().containsKey(touchKey);
            if (matched) {
                matchedLedgerKeys++;
                if (isBiz)
                    touchedBiz.add(touchKey);
                else
                    touchedModel.add(touchKey);
            } else {
                unresolvedLedgerKeys++;
                Map<String, Object> ghost = new LinkedHashMap<>();
                ghost.put("channel", "ledgerGhost");
                ghost.put("kind", kind);
                ghost.put("value", touchKey);
                ghost.put("reason", "no-static-node");
                ledgerGhosts.add(ghost);
            }
        }

        for (DeadSurfaceStaticInventory.StaticNode node : new TreeMap<>(
                inventory.bizActions()).values()) {
            String key = node.key();
            if (touchedBiz.contains(key))
                touched.add(key);
            else if (node.inbound() > 0)
                deadWithInbound.add(key);
            else
                untouched.add(key);
        }
        for (DeadSurfaceStaticInventory.StaticNode node : new TreeMap<>(
                inventory.modelResources()).values()) {
            String key = node.key();
            if (touchedModel.contains(key))
                touched.add(key);
            else if (node.inbound() > 0)
                deadWithInbound.add(key);
            else
                untouched.add(key);
        }

        List<Map<String, Object>> staticUnparseable = new ArrayList<>();
        for (DeadSurfaceStaticInventory.UnresolvedItem item : inventory.unresolved()) {
            Map<String, Object> item1 = new LinkedHashMap<>();
            item1.put("channel", item.channel());
            item1.put("kind", item.kind());
            item1.put("value", item.value());
            item1.put("reason", item.reason());
            staticUnparseable.add(item1);
        }

        Map<String, Object> states = new LinkedHashMap<>();
        states.put("touched", touched);
        states.put("untouched", untouched);
        states.put("deadWithInbound", deadWithInbound);

        Map<String, Object> unresolvedOut = new LinkedHashMap<>();
        unresolvedOut.put("ledgerKeysMissingStaticNode", ledgerGhosts);
        unresolvedOut.put("staticNodesWithUnparseableName", staticUnparseable);

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("dataSource", blob.get("dataSource"));
        envelope.put("captureWindowStartMs", blob.get("captureWindowStartMs"));
        envelope.put("captureWindowEndMs", blob.get("captureWindowEndMs"));
        envelope.put("ledgerId", ledgerId);
        int denom = matchedLedgerKeys + unresolvedLedgerKeys;
        envelope.put("joinMismatchRate", denom == 0 ? null
                : (double) unresolvedLedgerKeys / denom);

        Map<String, Object> ret = new LinkedHashMap<>();
        ret.put("states", states);
        ret.put("unresolved", unresolvedOut);
        ret.put("envelope", envelope);
        return ret;
    }

    private Map<String, Object> readBlob(String ledgerId) {
        byte[] bytes = requireStore().getContent(TouchLedgerBlobWriter.VFS_TOUCH_LEDGER_DIR,
                ledgerId + ".json");
        if (bytes == null)
            throw new NopException(NopRecorderErrors.ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_NOT_FOUND)
                    .param("ledgerId", ledgerId);
        try {
            return (Map<String, Object>) io.nop.api.core.json.JSON.parse(
                    new String(bytes, StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new NopException(NopRecorderErrors.ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_PARSE_FAIL)
                    .param("ledgerId", ledgerId).cause(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> sessionsOf(Map<String, Object> entry) {
        Object value = entry.get("sourceSessions");
        return value instanceof List ? (List<String>) value : java.util.Collections.emptyList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> entriesOf(Map<String, Object> blob, String ledgerId) {
        Object value = blob.get("entries");
        if (!(value instanceof List))
            throw new NopException(NopRecorderErrors.ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_PARSE_FAIL)
                    .param("ledgerId", ledgerId).param("reason", "missing entries[]");
        return (List<Map<String, Object>>) value;
    }
}
