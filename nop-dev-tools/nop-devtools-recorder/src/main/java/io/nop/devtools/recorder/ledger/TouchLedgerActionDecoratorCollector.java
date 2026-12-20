/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder.ledger;

import io.nop.api.core.annotations.ioc.InjectValue;
import io.nop.biz.decorator.IActionDecoratorCollector;
import io.nop.biz.model.BizActionModel;
import io.nop.core.context.action.IServiceActionDecorator;
import io.nop.core.reflect.IFunctionModel;
import io.nop.devtools.recorder.RecordingContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * biz action 触达账本采集器（observability-analysis-fusion WI3，Plan 2636）。
 *
 * <p>复用 WI2 建立的 {@code IActionDecoratorCollector} by-type collect 面
 * （biz-defaults.beans.xml 两处 collect 点），在装饰后的 action 包装内、
 * **执行原 action 之前、调用方线程**上记账（invoke-start 语义：同步与 async action
 * 均在启动线程确定性落账，触达 ≠ 成功——异常路径同样计入）。</p>
 *
 * <p>绕过采样器：账本条目不是 span，与 OTel 采样决策无关。门控为显式语义：当前线程
 * 无 {@link RecordingContext}（生产常态）一次查找短路，零分配、零记账；有上下文但
 * store 无对应活跃会话时显式跳过并 WARN（不静默吞）；记账异常 WARN 隔离，绝不中断业务。
 * `nop.devtools.recorder.enabled=false` 时本 bean 不装配（beans 条件门控）。</p>
 *
 * <p>覆盖面裁定（延续 WI2）：{@link #collectDecorator(io.nop.biz.model.BizLoaderModel, List)}
 * 保持接口 default 空实现——query loader 不在静态图 biz action 节点全集内（Plan 2634
 * 既有裁定，非遗漏）。</p>
 */
public class TouchLedgerActionDecoratorCollector implements IActionDecoratorCollector {
    private static final Logger LOG = LoggerFactory.getLogger(TouchLedgerActionDecoratorCollector.class);

    private final TouchLedgerStore store;

    // plan 2646 Phase 3（T-2）：NopIoC 不注入 private 字段，可见性必须 ≥ protected，
    // 否则 @InjectValue 为死配置。生产 recorder-defaults.beans.xml 对本 bean 无 max-entries
    // property，@InjectValue 配置键是唯一注入路径。
    @InjectValue("@cfg:nop.devtools.recorder.touch-ledger.max-entries|10000")
    protected int maxEntries = 10_000;

    public TouchLedgerActionDecoratorCollector(TouchLedgerStore store) {
        this.store = store;
    }

    public TouchLedgerStore getStore() {
        return store;
    }

    public int getMaxEntries() {
        return maxEntries;
    }

    public void setMaxEntries(int maxEntries) {
        this.maxEntries = maxEntries;
    }

    @Override
    public void collectDecorator(IFunctionModel funcModel, List<IServiceActionDecorator> decorators) {
        // 无 biz 标识的旧路径不支持触达记账（标识携带重载见下）
    }

    @Override
    public void collectDecorator(BizActionModel actionModel, List<IServiceActionDecorator> decorators) {
        // 触达记账只走携带 bizObjName 的重载（Plan 2636 Key Decision 1）
    }

    @Override
    public void collectDecorator(String bizObjName, BizActionModel actionModel,
                                 List<IServiceActionDecorator> decorators) {
        if (bizObjName == null || actionModel == null || actionModel.getName() == null)
            return;
        decorators.add(new TouchLedgerActionDecorator(store, bizObjName, actionModel.getName()));
    }

    @Override
    public void collectDecorator(String bizObjName, String actionName, IFunctionModel funcModel,
                                 List<IServiceActionDecorator> decorators) {
        if (bizObjName == null)
            return;
        String name = actionName != null ? actionName
                : (funcModel != null ? funcModel.getName() : null);
        if (name == null)
            return;
        decorators.add(new TouchLedgerActionDecorator(store, bizObjName, name));
    }

    /**
     * 触达记账装饰器：invoke-start 记账先于原 action 执行。
     */
    static final class TouchLedgerActionDecorator implements io.nop.core.context.action.IServiceActionDecorator {
        private final TouchLedgerStore store;
        private final String bizMethod;

        TouchLedgerActionDecorator(TouchLedgerStore store, String bizObjName, String actionName) {
            this.store = store;
            this.bizMethod = bizObjName + "__" + actionName;
        }

        @Override
        public io.nop.core.context.action.IServiceAction decorate(
                io.nop.core.context.action.IServiceAction action) {
            return (request, selection, context) -> {
                recordTouch();
                return action.invoke(request, selection, context);
            };
        }

        private void recordTouch() {
            try {
                RecordingContext rc = RecordingContext.current();
                if (rc == null)
                    return; // 生产常态：无录制上下文，显式门控短路
                if (!store.hasSession(rc.recordingSessionId())) {
                    LOG.warn("nop.devtools.recorder.touch-ledger.no-active-session:sessionId={},bizMethod={}",
                            rc.recordingSessionId(), bizMethod);
                    return;
                }
                store.ledgerFor(rc.recordingSessionId()).record(TouchLedger.KIND_BIZ_ACTION, bizMethod,
                        rc.recordingSessionId());
            } catch (Exception e) {
                // 记账故障绝不中断业务（录制防御性隔离纪律）
                LOG.warn("nop.devtools.recorder.touch-ledger.record-fail:bizMethod={}", bizMethod, e);
            }
        }
    }
}
