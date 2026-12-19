/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder.ledger;

import io.nop.api.core.context.ContextProvider;
import io.nop.biz.model.BizActionModel;
import io.nop.biz.decorator.IActionDecoratorCollector;
import io.nop.api.core.context.BaseContext;
import io.nop.core.context.action.IServiceAction;
import io.nop.devtools.recorder.LiveRecordingSession;
import io.nop.devtools.recorder.RecordingConstants;
import io.nop.devtools.recorder.RecordingContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability-analysis-fusion WI3（Plan 2636）collector 单测：录制请求内 biz invoke
 * 记账、非录制态零记账（两态）、异常 action 仍记账（invoke-start 语义）、async action
 * 启动线程记账。
 */
public class TestTouchLedgerActionDecoratorCollector {

    private TouchLedgerStore store = new TouchLedgerStore(100);

    @AfterEach
    void tearDown() {
        ContextProvider.setContextAttr(RecordingConstants.ATTR_RECORDING_CONTEXT, null);
    }

    private void attachRecordingContext(String sessionId) {
        LiveRecordingSession session = new LiveRecordingSession(sessionId, "gw", "tester", 1024, 100);
        // fork 内容器已初始化 ContextProvider（provider-already-initialized 契约）：
        // 经 setContextAttr 在既有上下文上写录制属性槽，不重复注册 provider
        ContextProvider.setContextAttr(RecordingConstants.ATTR_RECORDING_CONTEXT,
                new RecordingContext(session));
    }

    private List<io.nop.core.context.action.IServiceActionDecorator> collect(String bizObj, String action) {
        IActionDecoratorCollector collector = new TouchLedgerActionDecoratorCollector(store);
        List<io.nop.core.context.action.IServiceActionDecorator> decorators = new ArrayList<>();
        BizActionModel model = new BizActionModel();
        model.setName(action);
        collector.collectDecorator(bizObj, model, decorators);
        return decorators;
    }

    private IServiceAction decorate(String bizObj, String action, IServiceAction inner) {
        return collect(bizObj, action).get(0).decorate(inner);
    }

    /**
     * 录制请求内 invoke 记账：bizAction:{bizObj}__{action} 落账本。
     */
    @Test
    public void testRecordedInsideRecordingContext() {
        attachRecordingContext("sess-1");
        store.ledgerFor("sess-1"); // 会话活跃（真实流程由 session create 时注册）

        AtomicInteger calls = new AtomicInteger();
        IServiceAction decorated = decorate("MyObject", "get", (req, sel, ctx) -> {
            calls.incrementAndGet();
            return "ok";
        });
        assertEquals("ok", decorated.invoke(null, null, null));
        assertEquals(1, calls.get());

        TouchLedger ledger = store.ledgerFor("sess-1");
        assertEquals(1, ledger.size());
        assertNotNull(ledger.query().get("bizAction:MyObject__get"));
    }

    /**
     * 非录制态两态零记账：无录制上下文（生产常态）；有上下文但 store 无对应活跃会话。
     */
    @Test
    public void testNoRecordingNoLedgerEntry() {
        // 态 1：无上下文
        IServiceAction decorated = decorate("MyObject", "get", (req, sel, ctx) -> "ok");
        assertEquals("ok", decorated.invoke(null, null, null));
        assertEquals(0, ledgerCountOrNull("sess-1"));
        assertEquals(0, ledgerCountOrNull("sess-x"));

        // 态 2：有上下文但会话不存在于 store
        attachRecordingContext("sess-gone");
        assertEquals("ok", decorated.invoke(null, null, null));
        assertEquals(0, ledgerCountOrNull("sess-gone"));
    }

    private int ledgerCountOrNull(String sessionId) {
        if (!store.hasSession(sessionId))
            return 0;
        return store.ledgerFor(sessionId).size();
    }

    /**
     * 异常 action 仍记账：invoke-start 语义，触达 ≠ 成功。
     */
    @Test
    public void testExceptionActionStillRecorded() {
        attachRecordingContext("sess-2");
        store.ledgerFor("sess-2");

        IServiceAction decorated = decorate("MyObject", "del", (req, sel, ctx) -> {
            throw new IllegalStateException("biz-fail");
        });
        try {
            decorated.invoke(null, null, null);
            org.junit.jupiter.api.Assertions.fail("must rethrow");
        } catch (IllegalStateException e) {
            // 只断言类型与传播（见 plan 2634 lint 裁定）
            assertNull(e.getCause());
        }
        assertEquals(1, store.ledgerFor("sess-2").size());
    }

    /**
     * async action：启动线程记账——invoke 返回前账本已落（不依赖完成线程）。
     */
    @Test
    public void testAsyncActionRecordedAtInvokeStart() throws Exception {
        attachRecordingContext("sess-3");
        store.ledgerFor("sess-3");

        IServiceAction inner = (req, sel, ctx) -> CompletableFuture.completedFuture("async-ok");
        IServiceAction decorated = decorate("MyObject", "load", inner);

        CompletableFuture<Object> stage = (CompletableFuture<Object>) decorated.invoke(null, null, null);
        // invoke 已返回：无论 stage 是否完成，记账必须在启动线程完成
        assertEquals(1, store.ledgerFor("sess-3").size());
        assertEquals("async-ok", stage.get());
    }

    /**
     * 装配面形态：collector 产出 IServiceActionDecorator（进 biz-defaults by-type collect）。
     */
    @Test
    public void testCollectorProducesDecorator() {
        attachRecordingContext("sess-4");
        List<io.nop.core.context.action.IServiceActionDecorator> decorators = collect("MyObject", "get");
        assertEquals(1, decorators.size());
    }
}
