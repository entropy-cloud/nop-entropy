/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.trace;

import java.util.Map;

/**
 * no-op 默认实现：行为不低于现状的后备路径。startSpan 维护线程局部 trace 状态
 * （进入时无 trace 则生成新 traceId，退出时恢复），currentTraceId 返回局部生成器当前值。
 * 无锁、无 I/O；span 为共享无状态单例。
 *
 * <p>跨进程传播与 OTel Context 读取分支由 WI2/WI3 的适配层提供。</p>
 */
public final class NoopTraceFacade implements TraceFacade {
    public static final NoopTraceFacade INSTANCE = new NoopTraceFacade();

    private static final ThreadLocal<LocalState> STATE = new ThreadLocal<>();

    private record LocalState(String traceId, String spanId, LocalState prev) {
    }

    private NoopTraceFacade() {
    }

    @Override
    public TraceScope startSpan(String name, Map<String, Object> attributes) {
        LocalState cur = STATE.get();
        String traceId = cur != null ? cur.traceId() : TraceIds.newTraceId();
        String spanId = TraceIds.newSpanId();
        LocalState next = new LocalState(traceId, spanId, cur);
        STATE.set(next);
        return new LocalTraceScope(cur);
    }

    public String currentTraceId() {
        return peekTraceId();
    }

    /**
     * observability WI3（Plan 2621）：捕获当前局部 trace 状态快照（无状态时为空 scope）。
     */
    public TraceScope captureScope() {
        LocalState cur = STATE.get();
        if (cur == null)
            return EMPTY_SCOPE;
        return new LocalTraceScope(cur);
    }

    /**
     * observability WI3（Plan 2621）：以给定 traceId 建立局部作用域（跨线程恢复视图用）。
     */
    public TraceScope attachTraceId(String traceId) {
        LocalState cur = STATE.get();
        LocalState next = new LocalState(traceId, TraceIds.newSpanId(), cur);
        STATE.set(next);
        return new LocalTraceScope(cur);
    }

    private static final TraceScope EMPTY_SCOPE = new TraceScope() {
        @Override
        public ITraceSpan getSpan() {
            return NoopTraceSpan.INSTANCE;
        }

        @Override
        public String getTraceId() {
            return null;
        }

        @Override
        public void close() {
            // 空 scope：无状态需要恢复
        }
    };

    /**
     * 只读访问当前线程局部 traceId（无则 null）。public 仅为门面实现族（如 nop-observability 的
     * OTel 实现）共享「OTel 值 → 局部生成器值」读序的后备分支，非一般用途 API。
     */
    public static String peekTraceId() {
        LocalState cur = STATE.get();
        return cur == null ? null : cur.traceId();
    }

    /**
     * 只读访问当前线程局部 spanId（无则 null）。共享读序用途同 {@link #peekTraceId()}。
     */
    public static String peekSpanId() {
        LocalState cur = STATE.get();
        return cur == null ? null : cur.spanId();
    }

    private static final class LocalTraceScope implements TraceScope {
        private final LocalState prev;
        private boolean closed;
        private boolean detached;

        LocalTraceScope(LocalState prev) {
            this.prev = prev;
        }

        @Override
        public ITraceSpan getSpan() {
            return NoopTraceSpan.INSTANCE;
        }

        @Override
        public String getTraceId() { return NoopTraceFacade.peekTraceId(); }

        /**
         * plan 2646 T-1：解除开启线程绑定（恢复 prev）但不结束 span。必须在开启线程调用。
         */
        @Override
        public void detach() {
            if (detached || closed)
                return;
            detached = true;
            if (prev == null)
                STATE.remove();
            else
                STATE.set(prev);
        }

        @Override
        public void close() {
            if (closed)
                return;
            closed = true;
            // detach 后不再触碰线程状态（完成回调只补 span 结束语义）
            if (!detached) {
                if (prev == null)
                    STATE.remove();
                else
                    STATE.set(prev);
            }
        }
    }
}
