/**
 * Copyright (c) 2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.context.IContext;
import io.nop.api.core.recording.IRecordingCacheGuard;

import java.util.LinkedHashMap;
import java.util.Map;

import static io.nop.devtools.recorder.RecordingConstants.ATTR_RECORDING_CONTEXT;

/**
 * {@link IRecordingCacheGuard} 录制侧实现（plan 2598 Phase 1 接口 + Phase 3 落地）：
 * 从当前线程 IContext 属性槽读取 {@link RecordingContext}，录制活跃时
 * {@code shouldSkipActionCache()} 返回 true（跳过 action 结果缓存直达底层 action，
 * 保证回放确定性），缓存命中经 {@code onActionCacheHit} 写入观测条目。
 * 无活跃录制时零分配快速返回；任何故障静默隔离。
 */
public class RecordingCacheGuard implements IRecordingCacheGuard {
    @Override
    public boolean shouldSkipActionCache() {
        RecordingContext recording = RecordingSlots.currentRecordingContext();
        return recording != null;
    }

    @Override
    public void onActionCacheHit(String cacheName, Object key) {
        try {
            RecordingContext recording = RecordingSlots.currentRecordingContext();
            if (recording == null)
                return;

            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("kind", "action-cache-hit");
            entry.put("recordingSessionId", recording.recordingSessionId());
            entry.put("serverSeq", recording.session().nextServerSeq());
            entry.put("cacheName", cacheName);
            entry.put("cacheKey", key == null ? null : String.valueOf(key));
            recording.append(entry);
        } catch (Throwable e) {
            // 防御性隔离
        }
    }

    /**
     * 把守卫实例写入 IContext 属性槽（由 RecordingHttpServerFilter 在附着录制槽时调用）。
     */
    public static void attach(IContext ctx) {
        if (ctx != null)
            ctx.setAttribute(io.nop.api.core.ApiConstants.ATTR_RECORDING_CACHE_GUARD, INSTANCE);
    }

    public static final IRecordingCacheGuard INSTANCE = new RecordingCacheGuard();
}
