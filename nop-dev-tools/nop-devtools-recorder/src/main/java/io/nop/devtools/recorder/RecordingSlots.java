/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.context.IContext;

import static io.nop.devtools.recorder.RecordingConstants.ATTR_RECORDING_CONTEXT;

/**
 * 录制属性槽读取入口（plan 2598 Phase 3）：供无 IContext 形参的采集点
 * （ORM interceptor、VarCollector、DaoMetrics wrapper）经当前线程上下文读取
 * {@link RecordingConstants#ATTR_RECORDING_CONTEXT} 属性槽。
 */
final class RecordingSlots {
    private RecordingSlots() {
    }

    static RecordingContext currentRecordingContext() {
        IContext ctx = ContextProvider.currentContext();
        if (ctx == null)
            return null;
        Object value = ctx.getAttribute(ATTR_RECORDING_CONTEXT);
        return value instanceof RecordingContext ? (RecordingContext) value : null;
    }
}
