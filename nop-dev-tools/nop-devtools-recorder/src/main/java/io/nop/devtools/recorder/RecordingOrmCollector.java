/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.dao.utils.DaoHelper;
import io.nop.dao.txn.ITransaction;
import io.nop.dao.txn.ITransactionListener;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.orm.IOrmInterceptor;
import io.nop.orm.IOrmEntity;
import io.nop.orm.OrmEntityState;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 事务感知 ORM 收集器（plan 2598 Phase 3）。声明为受 {@code nop.devtools.recorder.enabled}
 * 门控的 IoC Bean，由 orm-defaults.beans.xml 既有 {@code ioc:collect-beans by-type=IOrmInterceptor}
 * 自动注册至 {@code nopOrmSessionFactory}——无需改动 orm-defaults。
 *
 * <ul>
 *   <li>{@code postLoad}：经 {@code orm_forEachInitedProp} 采集非脏列 Before-Image
 *       （按列 putIfAbsent；排除本会话新建行；无主键实体登记 {@code no-pk-entity}）；</li>
 *   <li>{@code postSave/postUpdate/postDelete}：按有效 querySpace 经
 *       {@code ITransactionTemplate.getRegisteredTransaction} 查找活跃事务并绑定
 *       {@link ITransactionListener}——{@code onAfterCompletion} 区分 COMMIT/ROLLBACK 晋升或丢弃，
 *       {@code onClose} 清理残留并登记 {@code txn-before-commit-failed}。</li>
 * </ul>
 *
 * <p>防御性隔离：所有采集点包裹 try/catch——录制故障绝不中断 ORM 业务。
 */
public class RecordingOrmCollector implements IOrmInterceptor {
    static final String ATTR_TXN_BUFFERS = "orm.txnBuffers";

    private ITransactionTemplate transactionTemplate;

    public RecordingOrmCollector() {
    }

    public RecordingOrmCollector(ITransactionTemplate transactionTemplate) {
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 经 ioc:lazy-property 注入（plan 2598 Phase 5）：orm-defaults collect-beans 在
     * nopOrmSessionFactory 装配期收集本拦截器，构造期直接 ref nopTransactionTemplate
     * 会形成 ormTemplate → ormSessionFactory → interceptors → collector → ormTemplate
     * 自等待环；惰性属性注入断开该环（与 nopDefaultTransactionListener 同款）。
     */
    public void setTransactionTemplate(ITransactionTemplate transactionTemplate) {
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public void postLoad(IOrmEntity entity) {
        try {
            if (entity == null)
                return;
            RecordingContext recording = RecordingSlots.currentRecordingContext();
            if (recording == null)
                return;

            Object id = entity.orm_id();
            if (id == null) {
                appendNoPkEntity(recording, entity, "load");
                return;
            }
            String rowKey = rowKey(entity);
            if (recording.isCreatedRow(rowKey))
                return;

            Map<String, Object> columns = new LinkedHashMap<>();
            entity.orm_forEachInitedProp((value, propId) -> {
                if (!entity.orm_propDirty(propId)) {
                    String name = entity.orm_propName(propId);
                    if (name != null)
                        columns.put(name, value);
                }
            });
            if (columns.isEmpty())
                return;
            recording.mergeBeforeImage(rowKey, columns);
            // plan 2598 Phase 5：只读行也登记 orm-read 条目——readSet（夹具/血缘锁边）此前
            // 仅能从写操作条目的 beforeImage 聚合，纯读路径会产生空 readSet
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("kind", "orm-read");
            entry.put("recordingSessionId", recording.recordingSessionId());
            entry.put("entity", entity.orm_entityName());
            entry.put("rowKey", rowKey);
            entry.put("beforeImage", new LinkedHashMap<>(columns));
            recording.append(entry);
        } catch (Throwable e) {
            // 防御性隔离
        }
    }

    @Override
    public void postSave(IOrmEntity entity) {
        try {
            if (entity == null)
                return;
            RecordingContext recording = RecordingSlots.currentRecordingContext();
            if (recording == null)
                return;

            OrmEntityState state = entity.orm_state();
            if (state != null && state.isUnsaved() && entity.orm_id() != null)
                recording.markCreatedRow(rowKey(entity));

            bindTransactionListener(recording, entity, "insert");
        } catch (Throwable e) {
            // 防御性隔离
        }
    }

    @Override
    public void postUpdate(IOrmEntity entity) {
        try {
            if (entity == null)
                return;
            RecordingContext recording = RecordingSlots.currentRecordingContext();
            if (recording == null)
                return;
            bindTransactionListener(recording, entity, "update");
        } catch (Throwable e) {
            // 防御性隔离
        }
    }

    @Override
    public void postDelete(IOrmEntity entity) {
        try {
            if (entity == null)
                return;
            RecordingContext recording = RecordingSlots.currentRecordingContext();
            if (recording == null)
                return;
            bindTransactionListener(recording, entity, "delete");
        } catch (Throwable e) {
            // 防御性隔离
        }
    }

    /** 最近一次 ORM 写绑定的事务标识（FT3.1：graphql/rpc 完成语据此关联所属事务）。 */
    static final String ATTR_LAST_TXN_ID = "orm.lastTxnId";

    private void bindTransactionListener(RecordingContext recording, IOrmEntity entity, String op) {
        String querySpace = querySpace(entity);
        Map<String, Object> buffers = recording.attribute(ATTR_TXN_BUFFERS);

        String bufferKey;
        ITransaction txn = null;
        try {
            txn = transactionTemplate == null ? null : transactionTemplate.getRegisteredTransaction(querySpace);
        } catch (Throwable e) {
            // querySpace 未注册等：按无事务处理
            txn = null;
        }
        // 无事务写 null 会在 ConcurrentHashMap 上抛 NPE，导致整个 bind 被防御性 catch 吞掉
        recording.setCollectorValue(ATTR_LAST_TXN_ID,
                txn == null ? "-" : String.valueOf(System.identityHashCode(txn)));

        TxnBuffer buffer;
        if (txn == null) {
            // 无活跃事务：暂存 pending，提交感知缺失时在请求结束前保持 pending（不晋升）
            bufferKey = "pending:" + querySpace;
            buffer = (TxnBuffer) buffers.get(bufferKey);
            if (buffer == null) {
                buffer = new TxnBuffer(recording, null, querySpace, true);
                buffers.put(bufferKey, buffer);
            }
        } else {
            bufferKey = "txn:" + System.identityHashCode(txn);
            synchronized (buffers) {
                buffer = (TxnBuffer) buffers.get(bufferKey);
                if (buffer == null) {
                    buffer = new TxnBuffer(recording, txn, querySpace, false);
                    buffers.put(bufferKey, buffer);
                    txn.addListener(buffer);
                }
            }
        }
        buffer.record(entity, op);
    }

    private String querySpace(IOrmEntity entity) {
        try {
            if (entity.orm_entityModel() == null)
                return DaoHelper.normalizeQuerySpace(null);
            return DaoHelper.normalizeQuerySpace(entity.orm_entityModel().getQuerySpace());
        } catch (Throwable e) {
            return DaoHelper.normalizeQuerySpace(null);
        }
    }

    static String rowKey(IOrmEntity entity) {
        return entity.orm_entityName() + "#" + entity.orm_idString();
    }

    private void appendNoPkEntity(RecordingContext recording, IOrmEntity entity, String op) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("kind", "no-pk-entity");
        entry.put("recordingSessionId", recording.recordingSessionId());
        entry.put("entity", entity.orm_entityName());
        entry.put("op", op);
        recording.append(entry);
    }

    /** 每事务一份采集缓冲；同一事务内 update→delete 抵消为净 delete（op 以最后一次为准，保留首次 Before-Image）。 */
    static class TxnBuffer implements ITransactionListener, RecordingContext.RequestScopedCollector {
        private final RecordingContext recording;
        private final ITransaction txn;
        private final String querySpace;
        private final boolean pending;
        private final Map<String, RowRecord> rows = new LinkedHashMap<>();
        private boolean completed;

        TxnBuffer(RecordingContext recording, ITransaction txn, String querySpace, boolean pending) {
            this.recording = recording;
            this.txn = txn;
            this.querySpace = querySpace;
            this.pending = pending;
        }

        synchronized void record(IOrmEntity entity, String op) {
            if (completed)
                return;
            String rowKey = rowKey(entity);
            RowRecord record = rows.get(rowKey);
            if (record == null) {
                record = new RowRecord(entity.orm_entityName());
                record.firstOp = op;
                rows.put(rowKey, record);
            }
            record.lastOp = op;
            Map<String, Object> before = recording.takeBeforeImage(rowKey);
            if (before != null) {
                if (record.beforeImage == null)
                    record.beforeImage = new LinkedHashMap<>();
                for (Map.Entry<String, Object> entry : before.entrySet())
                    record.beforeImage.putIfAbsent(entry.getKey(), entry.getValue());
            }
            // After-Image 快照（plan 2598 Phase 5 端到端补齐）：postSave/postUpdate 触发点上
            // 实体已携带本次写后的属性值；多次 flush 以最后一次快照为准（与 lastOp 语义对齐）。
            record.afterImage = captureAfterImage(entity);
        }

        static Map<String, Object> captureAfterImage(IOrmEntity entity) {
            Map<String, Object> image = new LinkedHashMap<>();
            entity.orm_forEachInitedProp((value, propId) -> {
                String name = entity.orm_propName(propId);
                if (name != null)
                    image.put(name, value);
            });
            return image;
        }

        @Override
        public void onAfterCompletion(ITransaction transaction, CompleteStatus status, Throwable exception) {
            synchronized (this) {
                if (completed)
                    return;
                completed = true;
                boolean promote = status == CompleteStatus.COMMIT;
                for (Map.Entry<String, RowRecord> entry : rows.entrySet()) {
                    RowRecord record = entry.getValue();
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("kind", promote ? "orm-change" : "orm-change-discarded");
                    out.put("serverSeq", recording.session().nextServerSeq());
                    out.put("txnId", txn == null ? null : String.valueOf(System.identityHashCode(txn)));
                    out.put("recordingSessionId", recording.recordingSessionId());
                    out.put("txnStatus", status.name());
                    out.put("querySpace", querySpace);
                    out.put("entity", record.entityName);
                    out.put("rowKey", entry.getKey());
                    out.put("firstOp", record.firstOp);
                    out.put("op", record.lastOp);
                    out.put("beforeImage", record.beforeImage);
                    out.put("afterImage", record.afterImage);
                    out.put("partialBeforeImage", record.beforeImage == null);
                    if (!promote)
                        out.put("reason", "txn-" + status.name().toLowerCase());
                    recording.append(out);
                }
            }
            detach(transaction);
        }

        @Override
        public void onClose(ITransaction transaction) {
            synchronized (this) {
                if (!completed) {
                    // beforeCommit 失败等残留：onClose 清理并如实登记
                    completed = true;
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("kind", "txn-before-commit-failed");
                    entry.put("recordingSessionId", recording.recordingSessionId());
                    entry.put("querySpace", querySpace);
                    entry.put("pendingRowCount", rows.size());
                    recording.append(entry);
                }
            }
            detach(transaction);
        }

        /** 请求结束仍无事务晋升（pending 缓冲）：按 txn-missing 丢弃，不冒充已提交变更。 */
        @Override
        public void onRequestComplete() {
            synchronized (this) {
                if (completed)
                    return;
                completed = true;
                for (Map.Entry<String, RowRecord> entry : rows.entrySet()) {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("kind", "orm-change-discarded");
                    out.put("serverSeq", recording.session().nextServerSeq());
                    out.put("txnId", txn == null ? null : String.valueOf(System.identityHashCode(txn)));
                    out.put("recordingSessionId", recording.recordingSessionId());
                    out.put("reason", "txn-missing");
                    out.put("querySpace", querySpace);
                    out.put("entity", entry.getValue().entityName);
                    out.put("rowKey", entry.getKey());
                    out.put("op", entry.getValue().lastOp);
                    recording.append(out);
                }
            }
        }

        private void detach(ITransaction transaction) {
            if (transaction == null)
                return;
            try {
                transaction.removeListener(this);
            } catch (Throwable e) {
                // 防御性隔离：事务已关闭时移除监听器失败可忽略
            }
            try {
                Map<String, Object> buffers = recording == null ? null : recording.attribute(ATTR_TXN_BUFFERS);
                if (buffers != null)
                    buffers.remove("txn:" + System.identityHashCode(transaction));
            } catch (Throwable e) {
                // 防御性隔离
            }
        }
    }

    static class RowRecord {
        final String entityName;
        String firstOp;
        String lastOp;
        Map<String, Object> beforeImage;
        Map<String, Object> afterImage;

        RowRecord(String entityName) {
            this.entityName = entityName;
        }
    }
}
