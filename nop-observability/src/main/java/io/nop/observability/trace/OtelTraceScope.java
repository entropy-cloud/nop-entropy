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

    @Override
    public void close() {
        if (closed)
            return;
        closed = true;
        try {
            span.end();
        } finally {
            otelScope.close();
        }
    }
}
