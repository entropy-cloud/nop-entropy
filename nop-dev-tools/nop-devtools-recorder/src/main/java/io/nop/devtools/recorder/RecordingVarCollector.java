/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.core.unittest.VarCollector;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@link VarCollector} 的录制桥接（plan 2598 Phase 3）。委托包装全局静态单例机制
 * （nop-core 既有 {@code registerInstance/instance}，零改动 nop-core）：注册本实例后，
 * {@code collectVar} 仅当当前线程上下文属性槽存在活跃 {@link RecordingContext} 时
 * 按录制会话隔离收集——非录制路径与既有行为一致（空实现），不产生全局副作用。
 *
 * <p>防御性隔离：收集故障只静默丢弃。
 */
public class RecordingVarCollector extends VarCollector {
    private final RecordingSessionManager sessionManager;
    private final VarCollector delegate;
    private volatile VarCollector previous;

    public RecordingVarCollector(RecordingSessionManager sessionManager) {
        this(sessionManager, VarCollector.instance());
    }

    public RecordingVarCollector(RecordingSessionManager sessionManager, VarCollector delegate) {
        this.sessionManager = sessionManager;
        this.delegate = delegate;
    }

    /** IoC init-method：注册为全局实例并记住先前实例。 */
    public synchronized void install() {
        if (previous != null)
            return;
        previous = VarCollector.instance();
        VarCollector.registerInstance(this);
    }

    /** IoC destroy-method：恢复先前实例，避免容器关闭后残留录制收集器。 */
    public synchronized void restore() {
        VarCollector prev = previous;
        previous = null;
        if (prev != null)
            VarCollector.registerInstance(prev);
    }

    @Override
    public void collectVar(String name, Object obj, String propName) {
        try {
            RecordingContext recording = RecordingSlots.currentRecordingContext();
            if (recording == null) {
                if (delegate != null)
                    delegate.collectVar(name, obj, propName);
                return;
            }
            appendVar(recording, name, propName, obj == null ? null : String.valueOf(obj));
        } catch (Throwable e) {
            // 防御性隔离
        }
    }

    @Override
    public void collectVar(String name, Object value) {
        try {
            RecordingContext recording = RecordingSlots.currentRecordingContext();
            if (recording == null) {
                if (delegate != null)
                    delegate.collectVar(name, value);
                return;
            }
            appendVar(recording, name, null, value == null ? null : String.valueOf(value));
        } catch (Throwable e) {
            // 防御性隔离
        }
    }

    private void appendVar(RecordingContext recording, String name, String propName, String value) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("kind", "var");
        entry.put("recordingSessionId", recording.recordingSessionId());
        entry.put("serverSeq", recording.session().nextServerSeq());
        entry.put("name", name);
        entry.put("propName", propName);
        entry.put("value", value);
        recording.append(entry);
    }
}
