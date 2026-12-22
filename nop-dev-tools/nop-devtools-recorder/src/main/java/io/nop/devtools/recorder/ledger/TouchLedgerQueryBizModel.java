/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder.ledger;

import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.Description;
import io.nop.api.core.annotations.core.Locale;
import io.nop.api.core.annotations.core.Name;
import io.nop.api.core.annotations.core.Optional;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.api.core.exceptions.NopException;
import io.nop.devtools.gateway.store.DevToolsVfsStore;
import io.nop.devtools.recorder.NopRecorderErrors;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 触达账本查询面（observability-analysis-fusion WI4，Plan 2637）：按 ledgerId 读 blob、
 * 按 biz/模型维度汇总、按录制会话过滤、union/merge 多会话。admin 权限（范式同
 * DevTraceBizModel）。blob 数据来源为 `full`（绕过采样器的全量账本，WI3 语义纪律）；
 * 不做方法级粒度，不处理 join 失配（WI5 边界）。
 *
 * <p>blob 读取经 gateway {@code DevToolsVfsStore.getContent}（与
 * {@link TouchLedgerBlobWriter} 写入同一目录/单一访问点形态）；ledgerId 不存在或解析
 * 失败抛显式 {@link NopException}（不返回空结果冒充「无触达」）。</p>
 */
@Locale("zh-CN")
@BizModel("DevTouchLedger")
public class TouchLedgerQueryBizModel {

    private final DevToolsVfsStore store;

    public TouchLedgerQueryBizModel() {
        this(null);
    }

    /**
     * @param store 测试/装配注入（注入后读写同源）；null 时经
     *              {@link #requireStore()} 惰性解析（runtime → override 目录）。
     */
    public TouchLedgerQueryBizModel(DevToolsVfsStore store) {
        this.store = store;
    }

    /**
     * 按 ledgerId 读回账本 blob 全量（信封 + entries[]）。
     */
    @BizQuery
    @Auth(roles = "admin")
    @Description("按 ledgerId 读取触达账本 blob（信封 + entries 全量）")
    public Map<String, Object> getLedger(@Name("ledgerId") @Description("账本内容寻址 id") String ledgerId) {
        Map<String, Object> blob = readBlob(ledgerId);
        Map<String, Object> ret = new LinkedHashMap<>(blob);
        ret.put("ledgerId", ledgerId);
        return ret;
    }

    /**
     * 维度汇总：kind（bizAction/modelResource，可选）与 sessionId（按
     * entries[].sourceSessions 包含判定，可选）过滤后输出 touchKey → 计数聚合。
     */
    @BizQuery
    @Auth(roles = "admin")
    @Description("触达维度汇总（kind/sessionId 过滤，输出 touchKey 计数）")
    public List<Map<String, Object>> aggregate(
            @Name("ledgerId") @Description("账本内容寻址 id") String ledgerId,
            @Name("kind") @Optional @Description("触达维度：bizAction / modelResource") String kind,
            @Name("sessionId") @Optional @Description("按来源录制会话过滤") String sessionId) {
        Map<String, Object> blob = readBlob(ledgerId);
        List<Map<String, Object>> entries = entriesOf(blob, ledgerId);

        List<Map<String, Object>> ret = new ArrayList<>();
        for (Map<String, Object> entry : entries) {
            String entryKind = String.valueOf(entry.get("kind"));
            if (kind != null && !kind.isEmpty() && !kind.equals(entryKind))
                continue;
            List<String> sessions = sessionsOf(entry);
            if (sessionId != null && !sessionId.isEmpty() && !sessions.contains(sessionId))
                continue;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("kind", entryKind);
            item.put("touchKey", entry.get("touchKey"));
            item.put("count", entry.get("count"));
            item.put("sourceSessions", sessions);
            ret.add(item);
        }
        return ret;
    }

    /**
     * union/merge 多个账本 blob，产出新的内容寻址 blob 并返回新 ledgerId。
     */
    @BizQuery
    @Auth(roles = "admin")
    @Description("union/merge 多个账本 blob，返回新 ledgerId")
    public String merge(@Name("ledgerIds") @Description("待合并的 ledgerId 列表") List<String> ledgerIds) {
        if (ledgerIds == null || ledgerIds.isEmpty())
            throw new NopException(NopRecorderErrors.ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_MERGE_ARGS_EMPTY)
                    .param("reason", "merge requires at least one ledgerId");
        return new TouchLedgerBlobWriter(requireStore()).merge(ledgerIds.toArray(new String[0]));
    }

    private Map<String, Object> readBlob(String ledgerId) {
        // F-10（P2 triage）：ledgerId 白名单校验——内容寻址 id 恒为 64 位小写 hex，
        // 显式拒绝 `../../x` 形态的路径穿越（store.getContent 不做规范化校验）
        TouchLedgerBlobWriter.requireValidLedgerId(ledgerId);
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
    private static List<Map<String, Object>> entriesOf(Map<String, Object> blob, String ledgerId) {
        Object value = blob.get("entries");
        if (!(value instanceof List))
            throw new NopException(NopRecorderErrors.ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_PARSE_FAIL)
                    .param("ledgerId", ledgerId).param("reason", "missing entries[]");
        return (List<Map<String, Object>>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<String> sessionsOf(Map<String, Object> entry) {
        Object value = entry.get("sourceSessions");
        return value instanceof List ? (List<String>) value : java.util.Collections.emptyList();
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
}
