/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.observability.trace;

import io.nop.api.core.trace.ITraceSpan;
import io.nop.api.core.trace.TraceScope;
import io.opentelemetry.context.Scope;

/**
 * OTel span 作用域：close 时结束 OTel span 并关闭 OTel current-scope。重复 close 幂等。
 */
final class OtelTraceScope implements TraceScope {
    private final ITraceSpan span;
    private final Scope otelScope;
    private boolean closed;
    private boolean detached;

    OtelTraceScope(ITraceSpan span, Scope otelScope) {
        this.span = span;
        this.otelScope = otelScope;
    }

    @Override
    public ITraceSpan getSpan() {
        return span;
    }

    @Override
    public String getTraceId() {
        return span.getTraceId();
    }

    /**
     * plan 2646 T-1：解除开启线程的 OTel current-scope（必须在开启线程调用，OTel 1.58/1.63
     * ScopeImpl.close 跨线程被忽略），但不结束 span；随后 close() 只补 span 结束语义。
     */
    @Override
    public void detach() {
        if (detached || closed)
            return;
        detached = true;
        otelScope.close();
    }

    @Override
    public void close() {
        if (closed)
            return;
        closed = true;
        try {
            span.end();
        } finally {
            // detach 后不再触碰线程 current-scope（完成回调只补 span 结束语义）
            if (!detached)
                otelScope.close();
        }
    }
}
