/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.biz.impl;

import io.nop.api.core.ApiConstants;
import io.nop.api.core.beans.FieldSelectionBean;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.api.core.trace.TraceScope;
import io.nop.core.context.action.IServiceAction;
import io.nop.core.context.IServiceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * observability WI9（Plan 2627）Phase 2 验证：动作包装层 MDC nop-module 语义——
 * (a) 执行期间 MDC 含值（直连+代理/网关路径共用的 wrapModuleScope 收口点）；
 * (b) 异常路径 finally 后键被移除；(c) null 模块原样透传且不写键；
 * (d) 端到端：包装动作内嵌日志断言（执行期间 MDC 读取点）。
 */
public class TestBizActionModuleMdc {

    @AfterEach
    void resetProvider() {
        TraceFacadeProvider.registerInstance(null);
    }

    private IServiceContext nullCtx() {
        return null;
    }

    /**
     * (a) 执行期间 MDC 含 moduleId；正常完成后键被移除。
     */
    @Test
    public void testModuleMdcDuringActionAndRemovedAfter() {
        IServiceAction inner = (req, sel, ctx) -> MDC.get(ApiConstants.MDC_MODULE);
        IServiceAction wrapped = BizObjectBuilder.wrapModuleScope("demo", inner);

        // 执行期间内层读取 MDC（端到端：包装层→内层日志点的读取路径）
        Object during = wrapped.invoke(null, (FieldSelectionBean) null, nullCtx());
        assertEquals("demo", during);

        assertNull(MDC.get(ApiConstants.MDC_MODULE), "完成后键必须被 finally 移除");
    }

    /**
     * (b) 异常路径：finally 无条件移除，异常透传。
     */
    @Test
    public void testExceptionPathRemovesKey() {
        IServiceAction inner = (req, sel, ctx) -> {
            assertEquals("demo", MDC.get(ApiConstants.MDC_MODULE));
            throw new IllegalStateException("biz-fail");
        };
        IServiceAction wrapped = BizObjectBuilder.wrapModuleScope("demo", inner);

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> wrapped.invoke(null, (FieldSelectionBean) null, nullCtx()));
        assertNull(MDC.get(ApiConstants.MDC_MODULE), "异常路径后键必须被移除");
    }

    /**
     * (c) null 模块：原样透传，不写键。
     */
    @Test
    public void testNullModulePassthroughNoKey() {
        IServiceAction inner = (req, sel, ctx) -> MDC.get(ApiConstants.MDC_MODULE);
        IServiceAction action = BizObjectBuilder.wrapModuleScope(null, inner);

        // 同一实例（null 时不包装）
        assertSame(inner, action);
        Object during = action.invoke(null, (FieldSelectionBean) null, nullCtx());
        assertNull(during, "null 模块分支不得写入 MDC 键");
    }

    /**
     * (d) 端到端：包装动作内嵌日志断言——执行期间经门面读取 traceId（WI8 同款读取点），
     * 且与 no-op 门面 trace 视图一致（证明 MDC 写入与 trace 字段在同一线程上下文中共存）。
     */
    @Test
    public void testModuleMdcCoexistsWithTraceFields() {
        TraceFacadeProvider.registerInstance(null);
        IServiceAction inner = (req, sel, ctx) -> MDC.get(ApiConstants.MDC_MODULE) + "|"
                + TraceFacadeProvider.instance().currentTraceId();
        IServiceAction wrapped = BizObjectBuilder.wrapModuleScope("demo", inner);

        try (TraceScope ignored = io.nop.api.core.trace.NoopTraceFacade.INSTANCE.startSpan("probe")) {
            String expectedTraceId = TraceFacadeProvider.instance().currentTraceId();
            Object during = wrapped.invoke(null, (FieldSelectionBean) null, nullCtx());
            assertEquals("demo|" + expectedTraceId, during);
        }
    }
}
