/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.context.IContext;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.txn.ITransaction;
import io.nop.dao.txn.ITransactionListener;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.api.core.annotations.txn.TransactionPropagation;
import io.nop.dao.utils.DaoHelper;
import io.nop.devtools.recorder.export.RecordingBundleAssembler;
import io.nop.devtools.recorder.export.RecordingBundleData;
import io.nop.orm.IOrmEntity;
import io.nop.orm.support.OrmEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Supplier;

import static io.nop.devtools.recorder.RecordingConstants.ATTR_RECORDING_CONTEXT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 事务感知 {@link RecordingOrmCollector}（plan 2598 Phase 3）：COMMIT 晋升、ROLLBACK 丢弃、
 * onClose 清理残留并登记 txn-before-commit-failed、无主键实体登记 no-pk-entity、
 * 本会话新建行排除、update→delete 净抵消、防御性隔离。使用真实 nop-orm 接口
 * （OrmEntity 测试实体 + ITransactionTemplate/ITransaction 内存桩）。
 */
class TestRecordingOrmCollector {
    private RecordingSessionManager manager = new RecordingSessionManager();
    private TestTransactionTemplate template = new TestTransactionTemplate();
    private RecordingOrmCollector collector = new RecordingOrmCollector(template);
    private IContext ctx;

    @BeforeEach
    void setUp() {
        ctx = ContextProvider.newContext(true);
    }

    @AfterEach
    void tearDown() {
        if (ctx != null)
            ctx.close();
        manager.shutdown();
    }

    private LiveRecordingSession attachSession(String userId) {
        LiveRecordingSession session = manager.create("gw-1", userId);
        ctx.setAttribute(ATTR_RECORDING_CONTEXT, new RecordingContext(session));
        ctx.setUserId(userId);
        return session;
    }

    private List<Map<String, Object>> kinds(LiveRecordingSession session, String kind) {
        return session.entriesSnapshot().stream()
                .filter(e -> kind.equals(e.get("kind"))).toList();
    }

    /** 双列测试实体：sid 为主键（PROP_ID=1），name 为普通列（PROP_ID=2）。 */
    static class TestOrmEntity extends OrmEntity {
        static final int PROP_ID_SID = 1;
        static final int PROP_ID_NAME = 2;
        static final int PROP_ID_DETAIL = 3;
        private String sid;
        private String name;
        /** FT3.3：模拟懒加载列（初始未 inited，懒取后 init）。 */
        private String detail;
        boolean failOnPropName;

        TestOrmEntity(String sid, String name) {
            this.sid = sid;
            this.name = name;
            orm_state(io.nop.orm.OrmEntityState.MANAGED);
            // 直接置 inited 且非 dirty：模拟从数据库加载后的状态
            onInitProp(PROP_ID_SID);
            onInitProp(PROP_ID_NAME);
        }

        void markNameDirty(String newName) {
            this.name = newName;
            markPropDirty(PROP_ID_NAME, "old-" + name);
        }

        void setFailOnPropName() {
            this.failOnPropName = true;
        }

        @Override
        public int orm_propIdBound() {
            return PROP_ID_DETAIL + 1;
        }

        @Override
        public Object orm_propValue(int propId) {
            if (propId == PROP_ID_SID)
                return sid;
            if (propId == PROP_ID_NAME)
                return name;
            if (propId == PROP_ID_DETAIL)
                return detail;
            return null;
        }

        /** FT3.3：模拟懒加载列装载完成。 */
        void lazyLoadDetail(String value) {
            this.detail = value;
            onInitProp(PROP_ID_DETAIL);
        }

        @Override
        public String orm_propName(int propId) {
            if (failOnPropName)
                throw new IllegalStateException("collector isolation probe");
            if (propId == PROP_ID_SID)
                return "sid";
            if (propId == PROP_ID_NAME)
                return "name";
            if (propId == PROP_ID_DETAIL)
                return "detail";
            return null;
        }

        @Override
        public boolean orm_isPrimary(int propId) {
            return propId == PROP_ID_SID;
        }

        @Override
        public Object orm_id() {
            return sid;
        }

        @Override
        public String orm_entityName() {
            return "TestEntity";
        }

        @Override
        public void orm_unsetRef(String propName) {
        }

        @Override
        public boolean orm_refLoaded(String propName) {
            return true;
        }

        @Override
        public IOrmEntity cloneInstance() {
            return this;
        }
    }

    /** 内存事务：记录 listener 注册/移除与状态推进。 */
    static class TestTransaction implements ITransaction {
        final String txnGroup;
        final List<ITransactionListener> listeners = new CopyOnWriteArrayList<>();
        boolean closed;

        TestTransaction(String txnGroup) {
            this.txnGroup = txnGroup;
        }

        @Override
        public String getTxnGroup() {
            return txnGroup;
        }

        @Override
        public boolean isTransactionOpened() {
            return true;
        }

        @Override
        public void open() {
        }

        @Override
        public void close() {
            closed = true;
            for (ITransactionListener listener : listeners)
                listener.onClose(this);
        }

        @Override
        public void commit() {
            for (ITransactionListener listener : listeners)
                listener.onAfterCompletion(this, ITransactionListener.CompleteStatus.COMMIT, null);
        }

        @Override
        public void rollback(Throwable exception) {
            for (ITransactionListener listener : listeners)
                listener.onAfterCompletion(this, ITransactionListener.CompleteStatus.ROLLBACK, exception);
        }

        @Override
        public void markRollbackOnly(Throwable exception) {
        }

        @Override
        public boolean isRollbackOnly() {
            return false;
        }

        @Override
        public void addListener(ITransactionListener listener) {
            listeners.add(listener);
        }

        @Override
        public void removeListener(ITransactionListener listener) {
            listeners.remove(listener);
        }

        @Override
        public void addSubTransaction(ITransaction subTxn) {
        }

        @Override
        public boolean removeSubTransaction(ITransaction subTxn) {
            return false;
        }

        @Override
        public ITransaction getSubTransaction(String txnGroup) {
            return null;
        }

        @Override
        public Collection<ITransaction> getSubTransactions() {
            return List.of();
        }
    }

    /** ITransactionTemplate 内存桩：仅支持 getRegisteredTransaction 查找。 */
    static class TestTransactionTemplate implements ITransactionTemplate {
        final Map<String, ITransaction> registered = new LinkedHashMap<>();

        @Override
        public boolean isQuerySpaceDefined(String querySpace) {
            return true;
        }

        @Override
        public IDialect getDialectForQuerySpace(String querySpace) {
            return null;
        }

        @Override
        public java.sql.Connection openConnection(String querySpace) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getMainTxnGroup(String txnGroup) {
            return txnGroup;
        }

        @Override
        public ITransaction getRegisteredTransaction(String txnGroup) {
            return registered.get(txnGroup);
        }

        @Override
        public <T> T runWithoutTransaction(String txnGroup, Supplier<T> task) {
            return task.get();
        }

        @Override
        public <T> T runInTransaction(String txnGroup, TransactionPropagation propagation,
                                      Function<ITransaction, T> task) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> CompletionStage<T> runInTransactionAsync(String txnGroup, TransactionPropagation propagation,
                                                            Function<ITransaction, CompletionStage<T>> task) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void commitPromotesBeforeImage() {
        LiveRecordingSession session = attachSession("u1");
        TestTransaction txn = new TestTransaction(DaoHelper.normalizeQuerySpace(null));
        template.registered.put(txn.txnGroup, txn);

        TestOrmEntity entity = new TestOrmEntity("id-1", "alice");
        collector.postLoad(entity);
        entity.markNameDirty("bob");
        collector.postUpdate(entity);

        assertEquals(1, txn.listeners.size());
        txn.commit();

        List<Map<String, Object>> changes = kinds(session, "orm-change");
        assertEquals(1, changes.size());
        assertEquals("update", changes.get(0).get("op"));
        assertEquals("COMMIT", changes.get(0).get("txnStatus"));
        assertNotNull(changes.get(0).get("beforeImage"));
        @SuppressWarnings("unchecked")
        Map<String, Object> before = (Map<String, Object>) changes.get(0).get("beforeImage");
        assertEquals("id-1", before.get("sid"));
        // 非脏列采集的是加载期值（Before-Image），不是提交期值
        assertEquals("alice", before.get("name"));
        assertEquals("TestEntity#id-1", changes.get(0).get("rowKey"));
    }

    @Test
    void rollbackDiscardsChanges() {
        LiveRecordingSession session = attachSession("u1");
        TestTransaction txn = new TestTransaction(DaoHelper.normalizeQuerySpace(null));
        template.registered.put(txn.txnGroup, txn);

        TestOrmEntity entity = new TestOrmEntity("id-1", "alice");
        collector.postLoad(entity);
        entity.markNameDirty("bob");
        collector.postUpdate(entity);
        txn.rollback(new RuntimeException("biz"));

        List<Map<String, Object>> discarded = kinds(session, "orm-change-discarded");
        assertEquals(1, discarded.size());
        assertEquals("ROLLBACK", discarded.get(0).get("txnStatus"));
        assertTrue(kinds(session, "orm-change").isEmpty());
    }

    @Test
    void onCloseCleansResidualAndRegistersBeforeCommitFailed() {
        LiveRecordingSession session = attachSession("u1");
        TestTransaction txn = new TestTransaction(DaoHelper.normalizeQuerySpace(null));
        template.registered.put(txn.txnGroup, txn);

        TestOrmEntity entity = new TestOrmEntity("id-1", "alice");
        entity.markNameDirty("bob");
        collector.postUpdate(entity);

        // beforeCommit 阶段失败：事务直接 close，未走 onAfterCompletion
        txn.close();

        assertEquals(1, kinds(session, "txn-before-commit-failed").size());
        assertTrue(kinds(session, "orm-change").isEmpty());
    }

    @Test
    void noPrimaryKeyEntityRegistersNoPkEntry() {
        LiveRecordingSession session = attachSession("u1");
        TestOrmEntity entity = new TestOrmEntity(null, "anon");
        collector.postLoad(entity);
        assertEquals(1, kinds(session, "no-pk-entity").size());
    }

    @Test
    void sessionCreatedRowsAreExcludedFromBeforeImage() {
        LiveRecordingSession session = attachSession("u1");
        TestOrmEntity created = new TestOrmEntity("new-1", "new");
        created.orm_state(io.nop.orm.OrmEntityState.TRANSIENT);
        collector.postSave(created);
        // 同会话内再次读到该行：不得登记 Before-Image
        collector.postLoad(created);
        collector.postUpdate(created);

        TestTransaction txn = new TestTransaction(DaoHelper.normalizeQuerySpace(null));
        template.registered.put(txn.txnGroup, txn);
        collector.postDelete(created);
        txn.commit();

        // 变更帧仍登记（delete 已发生），但本会话新建行绝无 Before-Image
        List<Map<String, Object>> changes = kinds(session, "orm-change");
        assertEquals(1, changes.size());
        assertEquals("delete", changes.get(0).get("op"));
        assertNull(changes.get(0).get("beforeImage"));
    }

    @Test
    void updateThenDeleteNetsToDelete() {
        LiveRecordingSession session = attachSession("u1");
        TestTransaction txn = new TestTransaction(DaoHelper.normalizeQuerySpace(null));
        template.registered.put(txn.txnGroup, txn);

        TestOrmEntity entity = new TestOrmEntity("id-1", "alice");
        collector.postLoad(entity);
        entity.markNameDirty("bob");
        collector.postUpdate(entity);
        collector.postDelete(entity);
        txn.commit();

        List<Map<String, Object>> changes = kinds(session, "orm-change");
        assertEquals(1, changes.size());
        assertEquals("update", changes.get(0).get("firstOp"));
        assertEquals("delete", changes.get(0).get("op"));
    }

    @Test
    void pendingWithoutTransactionIsDiscardedAtRequestComplete() {
        LiveRecordingSession session = attachSession("u1");
        // 无注册事务
        TestOrmEntity entity = new TestOrmEntity("id-1", "alice");
        entity.markNameDirty("bob");
        collector.postUpdate(entity);

        RecordingContext recording = (RecordingContext) ctx.getAttribute(ATTR_RECORDING_CONTEXT);
        recording.completeRequest();

        List<Map<String, Object>> discarded = kinds(session, "orm-change-discarded");
        assertEquals(1, discarded.size());
        assertEquals("txn-missing", discarded.get(0).get("reason"));
    }

    @Test
    void collectorFailureDoesNotThrowIntoOrmEngine() {
        attachSession("u1");
        TestOrmEntity entity = new TestOrmEntity("id-1", "alice");
        entity.setFailOnPropName();
        // orm_propName 抛异常——采集点必须防御性隔离
        collector.postLoad(entity);
        collector.postUpdate(entity);
    }

    @Test
    void noRecordingContextIsNoOp() {
        // 不安装录制上下文：所有回调零副作用、零异常
        TestOrmEntity entity = new TestOrmEntity("id-1", "alice");
        collector.postLoad(entity);
        collector.postSave(entity);
        collector.postUpdate(entity);
        collector.postDelete(entity);
    }

    // ==== plan 2605 FT3.3/FT3.4：懒加载与封存期边界 ====

    /**
     * FT3.3：懒加载二次 postLoad——Before-Image 按列 putIfAbsent 首触值优先（不被懒加载
     * 值污染）、导出 readSet 按行去重不重复计数。
     */
    @Test
    void lazyLoadDoublePostLoadKeepsFirstBeforeImageAndSingleReadSetRow() throws Exception {
        LiveRecordingSession session = attachSession("u1");
        TestOrmEntity entity = new TestOrmEntity("id-1", "alice");
        collector.postLoad(entity);
        // 懒加载列装载后二次 postLoad（真实引擎：detail 装载触发重载回调）
        entity.lazyLoadDetail("lazy-value");
        collector.postLoad(entity);

        List<Map<String, Object>> reads = kinds(session, "orm-read");
        assertEquals(2, reads.size(), "两次 postLoad 各产出 orm-read（采集面如实）");
        Map<String, Object> firstImage = (Map<String, Object>) reads.get(0).get("beforeImage");
        assertNull(firstImage.get("detail"), "首触 Before-Image 不含懒加载列");

        // 导出面：readSet 按行去重 + before-image 不被懒加载值污染
        RecordingBundleData data = new RecordingBundleAssembler().assemble(session, null);
        List<Map<String, Object>> rows = data.readSetRows().get("TestEntity");
        assertEquals(1, rows == null ? 0 : rows.size(), "readSet 必须按行去重（懒加载 SQL 不重复计数）");
        assertNull(rows.get(0).get("detail"), "readSet 行不得被懒加载列污染");
    }

    /** FT3.4：会话内已修改行的 Before-Image 相对 After-Image 缺列 → partial-before-image gap。 */
    @Test
    void modifiedRowWithMissingColumnRegistersPartialBeforeImageGap() throws Exception {
        LiveRecordingSession session = attachSession("u1");
        TestTransaction txn = new TestTransaction(DaoHelper.normalizeQuerySpace(null));
        template.registered.put(txn.txnGroup, txn);

        TestOrmEntity entity = new TestOrmEntity("id-1", "alice");
        collector.postLoad(entity);
        entity.lazyLoadDetail("lazy-value");
        entity.markNameDirty("bob");
        collector.postUpdate(entity);
        txn.commit();

        RecordingBundleData data = new RecordingBundleAssembler().assemble(session, null);
        boolean found = data.captureGaps().stream()
                .anyMatch(g -> "partial-before-image".equals(g.get("kind"))
                        && "detail".equals(g.get("missingColumn")));
        assertTrue(found, "缺列修改行必须登记 partial-before-image gap: "
                + io.nop.core.lang.json.JsonTool.serialize(data.captureGaps(), true));
    }
}
