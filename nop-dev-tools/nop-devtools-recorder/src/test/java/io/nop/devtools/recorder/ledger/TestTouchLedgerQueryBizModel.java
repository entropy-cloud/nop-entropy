/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder.ledger;

import io.nop.api.core.exceptions.NopException;
import io.nop.devtools.gateway.store.DevToolsVfsStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability-analysis-fusion WI4（Plan 2637）查询面单测：getLedger 信封/entries
 * 一致性、aggregate 维度/会话过滤/交集、merge 读回、ledgerId 不存在显式抛错。
 * 装配面（XML 层 collect 归属）见 {@link TestTouchLedgerQueryWiring}；运行期端到端见
 * {@link TestTouchLedgerQueryEndToEnd}。
 */
public class TestTouchLedgerQueryBizModel {

    @TempDir
    File tempDir;

    

    @AfterEach
    void tearDown() {
        // 测试内不触全局状态（blob 均写入 @TempDir 隔离的 store）
    }

    private TouchLedgerQueryBizModel newQuery() {
        return new TouchLedgerQueryBizModel(new DevToolsVfsStore(tempDir));
    }

    private String writeBlob(String sessionId, String... bizKeys) {
        TouchLedger ledger = new TouchLedger(100);
        for (String key : bizKeys)
            ledger.record(TouchLedger.KIND_BIZ_ACTION, key, sessionId);
        return new TouchLedgerBlobWriter(new DevToolsVfsStore(tempDir)).write(ledger, sessionId, 100L, 200L);
    }

    /**
     * getLedger：信封字段 + entries 与写入内容一致。
     */
    @Test
    public void testGetLedgerEnvelopeAndEntries() {
        String ledgerId = writeBlob("sess-1", "A__x", "A__y");

        Map<String, Object> ret = newQuery().getLedger(ledgerId);
        assertEquals(ledgerId, ret.get("ledgerId"));
        assertEquals("full", ret.get("dataSource"));
        assertEquals(100L, ((Number) ret.get("captureWindowStartMs")).longValue());
        assertEquals(200L, ((Number) ret.get("captureWindowEndMs")).longValue());
        assertEquals(0, ((Number) ret.get("droppedCount")).intValue());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> entries = (List<Map<String, Object>>) ret.get("entries");
        assertEquals(2, entries.size());
        Map<String, Object> first = entries.get(0);
        assertEquals("bizAction", first.get("kind"));
        assertEquals("A__x", first.get("touchKey"));
        assertNotNull(first.get("sourceSessions"));
    }

    /**
     * aggregate：kind 维度汇总；sessionId 过滤（sourceSessions 包含判定）；交集。
     */
    @Test
    public void testAggregateKindAndSessionFilter() {
        TouchLedger ledger = new TouchLedger(100);
        ledger.record(TouchLedger.KIND_BIZ_ACTION, "A__x", "sess-a");
        ledger.record(TouchLedger.KIND_MODEL_RESOURCE, "/m1", "sess-a");
        ledger.record(TouchLedger.KIND_BIZ_ACTION, "B__y", "sess-b");
        String ledgerId = new TouchLedgerBlobWriter(new DevToolsVfsStore(tempDir))
                .write(ledger, "sess-a", 0, 1);

        // kind=bizAction 只保留 biz 维度
        List<Map<String, Object>> bizOnly = newQuery().aggregate(ledgerId, "bizAction", null);
        assertEquals(2, bizOnly.size());

        // sessionId=sess-b 只保留 sess-b 条目
        List<Map<String, Object>> sessB = newQuery().aggregate(ledgerId, null, "sess-b");
        assertEquals(1, sessB.size());
        assertEquals("B__y", sessB.get(0).get("touchKey"));

        // kind + sessionId 交集
        List<Map<String, Object>> both = newQuery().aggregate(ledgerId, "modelResource", "sess-a");
        assertEquals(1, both.size());
        assertEquals("/m1", both.get(0).get("touchKey"));
    }

    /**
     * merge：多 blob 返回新 ledgerId 且可 getLedger 读回 union（来源会话并集）。
     */
    @Test
    public void testMergeReadableBack() {
        String idA = writeBlob("sess-a", "A__x");
        String idB = writeBlob("sess-b", "B__y");

        String mergedId = newQuery().merge(Arrays.asList(idA, idB));
        Map<String, Object> merged = newQuery().getLedger(mergedId);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> entries = (List<Map<String, Object>>) merged.get("entries");
        assertEquals(2, entries.size());
        boolean hasA = false, hasB = false;
        for (Map<String, Object> e : entries) {
            hasA |= "A__x".equals(e.get("touchKey"));
            hasB |= "B__y".equals(e.get("touchKey"));
        }
        assertTrue(hasA && hasB, "merge must union both blobs");
    }

    /**
     * ledgerId 不存在：显式抛错而非空结果（Minimum Rules #24）。
     */
    @Test
    public void testUnknownLedgerIdFailsExplicitly() {
        assertThrows(NopException.class, () -> newQuery().getLedger("no-such-ledger"));
        assertThrows(NopException.class, () -> newQuery().aggregate("no-such-ledger", null, null));
    }

    /**
     * merge 入参为空：显式拒绝（独立错误码）。
     */
    @Test
    public void testMergeEmptyArgsRejected() {
        assertThrows(Exception.class, () -> newQuery().merge(null));
        assertThrows(Exception.class, () -> newQuery().merge(Collections.emptyList()));
    }

}
