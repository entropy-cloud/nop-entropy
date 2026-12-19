/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder.ledger;

import io.nop.core.resource.component.IResourceModelLoadListener;
import io.nop.core.resource.component.ResourceComponentManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 模型资源触达账本监听器（observability-analysis-fusion WI3，Plan 2636）。
 *
 * <p>仅在 {@link TouchLedgerStore} 存在活跃会话时注册到
 * {@link ResourceComponentManager}（会话全清后反注册），通知到达时对每个活跃会话记
 * {@code modelResource} 触达键（模型 resourcePath）。touch 语义：缓存命中与首次加载
 * 同视（Plan 2636 Key Decision 2 裁定）。</p>
 *
 * <p>注册/反注册经 {@link #install()}/{@link #uninstall()}，幂等；监听器自身异常由
 * 通知点隔离（nop-core WARN），此处 record 异常由调用方（collector 同款防御性隔离）
 * 兜底，不中断模型加载。</p>
 */
public class RecordingModelLoadListener implements IResourceModelLoadListener {
    private static final Logger LOG = LoggerFactory.getLogger(RecordingModelLoadListener.class);

    private final TouchLedgerStore store;
    private boolean installed;

    public RecordingModelLoadListener(TouchLedgerStore store) {
        this.store = store;
    }

    public synchronized void install() {
        if (installed)
            return;
        ResourceComponentManager.instanceAsManager().addModelLoadListener(this);
        installed = true;
    }

    public synchronized void uninstall() {
        if (!installed)
            return;
        ResourceComponentManager.instanceAsManager().removeModelLoadListener(this);
        installed = false;
    }

    public boolean isInstalled() {
        return installed;
    }

    @Override
    public void onModelLoaded(String resourcePath, long usedTimeMs) {
        for (String sessionId : store.activeSessionIds()) {
            try {
                store.ledgerFor(sessionId).record(TouchLedger.KIND_MODEL_RESOURCE, resourcePath, sessionId);
            } catch (Exception e) {
                // 记账故障绝不中断模型加载（录制防御性隔离纪律）
                LOG.warn("nop.devtools.recorder.touch-ledger.model-record-fail:resource={},sessionId={}",
                        resourcePath, sessionId, e);
            }
        }
    }
}
