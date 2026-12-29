/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.observability.trace;

import io.nop.api.core.trace.ITraceSpan;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * {@link ITraceSpan} 的 OTel 包装视图。属性存本地副本供只读视图；error 标注走
 * {@code recordException + StatusCode.ERROR}。
 */
final class OtelTraceSpan implements ITraceSpan {
    private final String name;
    private final Span span;
    private final Map<String, Object> attributes;
    private final boolean endable;

    OtelTraceSpan(String name, Span span, Map<String, Object> attributes) {
        this(name, span, attributes, true);
    }

    OtelTraceSpan(String name, Span span, Map<String, Object> attributes, boolean endable) {
        this.name = name;
        this.span = span;
        this.attributes = attributes == null ? Collections.emptyMap()
                : Collections.unmodifiableMap(new HashMap<>(attributes));
        this.endable = endable;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String getTraceId() {
        return span.getSpanContext().isValid() ? span.getSpanContext().getTraceId() : null;
    }

    @Override
    public String getSpanId() {
        return span.getSpanContext().isValid() ? span.getSpanContext().getSpanId() : null;
    }

    @Override
    public Map<String, Object> getAttributes() {
        return attributes;
    }

    @Override
    public ITraceSpan setAttribute(String attrName, Object value) {
        if (attrName != null && value != null)
            span.setAttribute(attrName, String.valueOf(value));
        return this;
    }

    @Override
    public void recordError(Throwable error) {
        if (error == null)
            return;
        span.recordException(error);
        span.setStatus(StatusCode.ERROR);
    }

    @Override
    public void end() {
        if (endable)
            span.end();
    }
}
