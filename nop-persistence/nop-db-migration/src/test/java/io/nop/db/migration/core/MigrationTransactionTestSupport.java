/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.annotations.txn.TransactionPropagation;
import io.nop.api.core.exceptions.NopException;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.txn.ITransaction;
import io.nop.dao.txn.ITransactionListener;
import io.nop.dao.txn.ITransactionTemplate;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.Supplier;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED;

/**
 * Test seams of the transaction path (D5/M9/D14): a capability override installed at the same
 * {@code jdbcTemplate.getDialectForQuerySpace} seam the engine reads, a recording transaction
 * template, and a lock that appends acquire/release to the same event list.
 */
final class MigrationTransactionTestSupport {

    private MigrationTransactionTestSupport() {
    }

    static IDialect withDdlTransactionSupport(IDialect delegate, boolean supported) {
        return (IDialect) Proxy.newProxyInstance(IDialect.class.getClassLoader(),
                new Class<?>[]{IDialect.class}, (proxy, method, args) -> {
                    if ("isSupportDdlTransaction".equals(method.getName())) {
                        return supported;
                    }
                    return invoke(proxy, delegate, method, args);
                });
    }

    static IJdbcTemplate jdbcSeam(IJdbcTemplate delegate, ITransactionTemplate txn,
                                  Function<String, IDialect> dialectResolver) {
        return (IJdbcTemplate) Proxy.newProxyInstance(IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "txn":
                            return txn;
                        case "getDialectForQuerySpace":
                            return dialectResolver.apply((String) args[0]);
                        default:
                            return invoke(proxy, delegate, method, args);
                    }
                });
    }

    private static Object invoke(Object proxy, Object target, Method method, Object[] args) throws Throwable {
        if (method.getDeclaringClass() == Object.class) {
            switch (method.getName()) {
                case "toString":
                    return target.toString();
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                default:
                    return null;
            }
        }
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /**
     * Recording wrapper of the real transaction template (D14/M3): it counts the
     * {@code runInTransaction} calls that really opened a unit transaction (a
     * {@code REQUIRES_NEW} or an already opened transaction; {@code SUPPORTS} is not counted),
     * counts direct {@code commit}/{@code rollback} calls made inside a unit, records the event
     * order and can simulate a commit that reports a failure after it committed.
     */
    static final class RecordingTransactionTemplate implements ITransactionTemplate {
        private final ITransactionTemplate delegate;
        private final List<String> events;
        private int scopeCount;
        private int txnCount;
        private int openedUnitCount;
        private int directCommitCount;
        private int directRollbackCount;
        private Runnable afterFirstOpenedUnit;

        RecordingTransactionTemplate(ITransactionTemplate delegate, List<String> events) {
            this.delegate = delegate;
            this.events = events;
        }

        void setAfterFirstOpenedUnit(Runnable afterFirstOpenedUnit) {
            this.afterFirstOpenedUnit = afterFirstOpenedUnit;
        }

        int getOpenedUnitCount() {
            return openedUnitCount;
        }

        int getDirectCommitCount() {
            return directCommitCount;
        }

        int getDirectRollbackCount() {
            return directRollbackCount;
        }

        @Override
        public boolean isQuerySpaceDefined(String querySpace) {
            return delegate.isQuerySpaceDefined(querySpace);
        }

        @Override
        public IDialect getDialectForQuerySpace(String querySpace) {
            return delegate.getDialectForQuerySpace(querySpace);
        }

        @Override
        public Connection openConnection(String querySpace) {
            return delegate.openConnection(querySpace);
        }

        @Override
        public String getMainTxnGroup(String txnGroup) {
            return delegate.getMainTxnGroup(txnGroup);
        }

        @Override
        public ITransaction getRegisteredTransaction(String txnGroup) {
            return delegate.getRegisteredTransaction(txnGroup);
        }

        @Override
        public <T> T runWithoutTransaction(String txnGroup, Supplier<T> task) {
            int id = ++scopeCount;
            events.add("scope-begin#" + id);
            try {
                return delegate.runWithoutTransaction(txnGroup, task);
            } finally {
                events.add("scope-end#" + id);
            }
        }

        @Override
        public <T> T runInTransaction(String txnGroup, TransactionPropagation propagation,
                                      Function<ITransaction, T> task) {
            int id = ++txnCount;
            events.add("txn-begin#" + id + ":" + propagation);
            boolean[] opened = {false};
            Function<ITransaction, T> wrapped = txn -> {
                if (propagation == TransactionPropagation.REQUIRES_NEW
                        || (txn != null && txn.isTransactionOpened())) {
                    openedUnitCount++;
                    opened[0] = true;
                }
                return task.apply(new RecordingTransaction(txn, this));
            };
            T result;
            try {
                result = delegate.runInTransaction(txnGroup, propagation, wrapped);
            } catch (RuntimeException | Error e) {
                events.add("txn-fail#" + id + ":" + propagation);
                throw e;
            }
            events.add("txn-end#" + id + ":" + propagation);

            Runnable hook = opened[0] ? afterFirstOpenedUnit : null;
            if (hook != null) {
                afterFirstOpenedUnit = null;
                hook.run();
                // the commit reported a failure although it committed: the outcome is unknown
                throw new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED);
            }
            return result;
        }

        @Override
        public <T> CompletionStage<T> runInTransactionAsync(String txnGroup,
                                                            TransactionPropagation propagation,
                                                            Function<ITransaction, CompletionStage<T>> task) {
            return delegate.runInTransactionAsync(txnGroup, propagation, task);
        }
    }

    /**
     * Transaction wrapper handed to the unit body: any direct {@code commit}/{@code rollback}
     * by the executor is counted (D14). The unit itself only marks rollback-only.
     */
    static final class RecordingTransaction implements ITransaction {
        private final ITransaction delegate;
        private final RecordingTransactionTemplate owner;

        RecordingTransaction(ITransaction delegate, RecordingTransactionTemplate owner) {
            this.delegate = delegate;
            this.owner = owner;
        }

        @Override
        public String getTxnGroup() {
            return delegate.getTxnGroup();
        }

        @Override
        public boolean isTransactionOpened() {
            return delegate.isTransactionOpened();
        }

        @Override
        public void open() {
            delegate.open();
        }

        @Override
        public void close() {
            delegate.close();
        }

        @Override
        public void commit() {
            owner.directCommitCount++;
            delegate.commit();
        }

        @Override
        public void rollback(Throwable exception) {
            owner.directRollbackCount++;
            delegate.rollback(exception);
        }

        @Override
        public void markRollbackOnly(Throwable exception) {
            delegate.markRollbackOnly(exception);
        }

        @Override
        public boolean isRollbackOnly() {
            return delegate.isRollbackOnly();
        }

        @Override
        public void addListener(ITransactionListener listener) {
            delegate.addListener(listener);
        }

        @Override
        public void removeListener(ITransactionListener listener) {
            delegate.removeListener(listener);
        }

        @Override
        public void addSubTransaction(ITransaction subTxn) {
            delegate.addSubTransaction(subTxn);
        }

        @Override
        public boolean removeSubTransaction(ITransaction subTxn) {
            return delegate.removeSubTransaction(subTxn);
        }

        @Override
        public ITransaction getSubTransaction(String txnGroup) {
            return delegate.getSubTransaction(txnGroup);
        }

        @Override
        public Collection<ITransaction> getSubTransactions() {
            return delegate.getSubTransactions();
        }
    }

    /**
     * Command lock that appends its acquire/release to the shared event list, so the test can
     * assert that acquisition happened in the first suspended scope and release in the last.
     */
    static final class OrderRecordingLock implements IMigrationLock {
        private final List<String> events;
        private final MigrationLeaseRegistry leaseRegistry = new MigrationLeaseRegistry();
        private volatile boolean held;

        OrderRecordingLock(List<String> events) {
            this.events = events;
        }

        @Override
        public MigrationLockProvider getProvider() {
            return MigrationLockProvider.GUARD_TABLE;
        }

        @Override
        public MigrationLeaseRegistry getLeaseRegistry() {
            return leaseRegistry;
        }

        @Override
        public long getLeaseTimeMillis() {
            return MigrationLockConfig.DEFAULT_LEASE_TIME_MILLIS;
        }

        @Override
        public IMigrationLockHandle acquire(String querySpace) {
            events.add("lock-acquire:" + querySpace);
            held = true;
            IMigrationLockHandle handle = new IMigrationLockHandle() {
                @Override
                public String getResourceId() {
                    return IMigrationLock.resourceId(querySpace);
                }

                @Override
                public String getHolderId() {
                    return "order-recording-holder";
                }

                @Override
                public boolean isHeld() {
                    return held;
                }

                @Override
                public boolean isHoldingLock() {
                    return held;
                }

                @Override
                public boolean renew() {
                    return held;
                }

                @Override
                public void release() {
                    if (!held) {
                        return;
                    }
                    leaseRegistry.unregister(this);
                    held = false;
                    events.add("lock-release:" + querySpace);
                }
            };
            leaseRegistry.register(handle);
            return handle;
        }
    }

    static List<String> events() {
        return new ArrayList<>();
    }
}
