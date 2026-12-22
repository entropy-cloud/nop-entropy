/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder.ledger;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.json.JSON;
import io.nop.devtools.gateway.store.DevToolsVfsStore;
import io.nop.devtools.recorder.NopRecorderErrors;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 触达账本 blob 持久化（observability-analysis-fusion WI3，Plan 2636）。
 *
 * <p>会话 SEALED 时将内存 union 集序列化为 JSON（含 kind/touchKey/count/firstSeen/
 * lastSeen/sourceSessions/captureWindow 诚实信封字段），{@code sha256(content)} 为
 * ledgerId，经 gateway {@code DevToolsVfsStore.putContent} 落
 * {@code /nop/devtools/touch-ledger/<ledgerId>.json}——同内容天然去重复用。
 * 写失败抛 {@link NopException}（不静默降级为「无账本」）。</p>
 *
 * <p>blob 数据来源声明为 {@code full}（全量、绕过采样器），区别于采样 trace——
 * WI4 查询面按 roadmap 语义纪律标注。</p>
 */
public class TouchLedgerBlobWriter {
    public static final String VFS_TOUCH_LEDGER_DIR = "/nop/devtools/touch-ledger/";

    private final DevToolsVfsStore store;

    public TouchLedgerBlobWriter() {
        this(null);
    }

    public TouchLedgerBlobWriter(DevToolsVfsStore store) {
        this.store = store;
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

    /**
     * 序列化并落盘；返回 ledgerId（内容寻址）。同 union 集重复调用产出同 ledgerId
     * （去重复用，不重写）。
     *
     * @param ledger         会话内存账本
     * @param sessionId      来源录制会话 id
     * @param captureStartMs 捕获窗口起点（record.start 时刻）
     * @param captureEndMs   捕获窗口终点（record.stop 时刻）
     */
    public String write(TouchLedger ledger, String sessionId, long captureStartMs, long captureEndMs) {
        Map<String, Object> blob = toBlob(ledger, sessionId, captureStartMs, captureEndMs);
        String content = JSON.stringify(blob);
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        String ledgerId = sha256Hex(bytes);
        try {
            requireStore().putContent(VFS_TOUCH_LEDGER_DIR, ledgerId + ".json", bytes);
        } catch (Exception e) {
            throw new NopException(NopRecorderErrors.ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_WRITE_FAIL)
                    .param("ledgerId", ledgerId).cause(e);
        }
        return ledgerId;
    }

    /**
     * merge 多个已持久化 blob：读内容 → union 合并 → 写新内容寻址 blob。
     * blob 间同键合并保留来源会话并集。
     */
    public String merge(String... ledgerIds) {
        TouchLedger merged = new TouchLedger(Integer.MAX_VALUE);
        for (String id : ledgerIds) {
            requireValidLedgerId(id);
            byte[] bytes = requireStore().getContent(VFS_TOUCH_LEDGER_DIR, id + ".json");
            if (bytes == null)
                throw new NopException(NopRecorderErrors.ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_WRITE_FAIL)
                        .param("reason", "blob not found").param("ledgerId", id);
            // 读回 union 集条目并累加进 merged
            Map<String, Object> blob = (Map<String, Object>) JSON.parse(new String(bytes, StandardCharsets.UTF_8));
            List<Map<String, Object>> entries = (List<Map<String, Object>>) blob.get("entries");
            if (entries != null) {
                for (Map<String, Object> e : entries) {
                    String kind = String.valueOf(e.get("kind"));
                    String touchKey = String.valueOf(e.get("touchKey"));
                    long count = e.get("count") instanceof Number ? ((Number) e.get("count")).longValue() : 1L;
                    List<String> sessions = (List<String>) e.get("sourceSessions");
                    // 批量并入（P2 triage F-08）：O(sessions) 而非 O(count)，且保留完整
                    // 来源会话并集（不再丢弃 sessions[0] 之外的来源）
                    merged.recordBatch(kind, touchKey, sessions, count);
                }
            }
        }
        // merge 结果重新序列化落盘（新内容寻址 blob）
        Map<String, Object> blob = toBlob(merged, null, 0L, System.currentTimeMillis());
        String content = JSON.stringify(blob);
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        String ledgerId = sha256Hex(bytes);
        try {
            requireStore().putContent(VFS_TOUCH_LEDGER_DIR, ledgerId + ".json", bytes);
        } catch (Exception e) {
            throw new NopException(NopRecorderErrors.ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_WRITE_FAIL)
                    .param("ledgerId", ledgerId).cause(e);
        }
        return ledgerId;
    }

    private Map<String, Object> toBlob(TouchLedger ledger, String sessionId, long captureStartMs,
                                       long captureEndMs) {
        Map<String, Object> blob = new LinkedHashMap<>();
        blob.put("dataSource", "full"); // 绕过采样器的全量账本（roadmap 语义纪律）
        blob.put("captureWindowStartMs", captureStartMs);
        blob.put("captureWindowEndMs", captureEndMs);
        blob.put("droppedCount", ledger.droppedCount());
        if (sessionId != null)
            blob.put("sourceSessions", java.util.List.of(sessionId));
        List<Map<String, Object>> entries = new ArrayList<>();
        for (TouchLedger.Entry e : ledger.query().values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("kind", e.kind());
            item.put("touchKey", e.touchKey());
            item.put("count", e.count());
            item.put("firstSeen", e.firstSeen());
            item.put("lastSeen", e.lastSeen());
            item.put("sourceSessions", new ArrayList<>(e.sourceSessions()));
            entries.add(item);
        }
        blob.put("entries", entries);
        return blob;
    }

    /** ledgerId 白名单校验（P2 triage F-10）：内容寻址 id 恒为 64 位小写 hex，拒绝路径穿越。 */
    static String requireValidLedgerId(String ledgerId) {
        if (ledgerId == null || !ledgerId.matches("^[a-f0-9]{64}$"))
            throw new NopException(NopRecorderErrors.ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_INVALID_ID)
                    .param("ledgerId", ledgerId);
        return ledgerId;
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(bytes);
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash)
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
