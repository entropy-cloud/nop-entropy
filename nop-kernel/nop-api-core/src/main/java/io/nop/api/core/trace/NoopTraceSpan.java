/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.trace;

import java.util.Collections;
import java.util.Map;

/**
 * no-op span：共享无状态单例。所有变更方法均为有意的 no-op 语义（门面契约的一部分），
 * 读取方法委托给当前线程的局部 trace 状态。
 */
public final class NoopTraceSpan implements ITraceSpan {
    public static final NoopTraceSpan INSTANCE = new NoopTraceSpan();

    private static final String NOOP_NAME = "noop";

    private NoopTraceSpan() {
    }

    @Override
    public String getName() {
        return NOOP_NAME;
    }

    @Override
    public String getTraceId() {
        return NoopTraceFacade.peekTraceId();
    }

    @Override
    public String getSpanId() {
        return NoopTraceFacade.currentSpanId();
    }

    @Override
    public Map<String, Object> getAttributes() {
        return Collections.emptyMap();
    }

    @Override
    public ITraceSpan setAttribute(String name, Object value) {
        // 有意忽略：no-op 路径不存储属性
        return this;
    }

    @Override
    public void recordError(Throwable error) {
        // 有意忽略：no-op 路径不记录错误
    }

    @Override
    public void end() {
        // 有意忽略：生命周期由 LocalTraceScope 管理
    }
}
