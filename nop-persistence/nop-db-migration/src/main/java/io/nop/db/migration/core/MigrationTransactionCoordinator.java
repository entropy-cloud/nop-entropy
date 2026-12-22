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
import io.nop.dao.api.QuerySpaceEnv;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.txn.ITransaction;
import io.nop.dao.txn.ITransactionTemplate;

import java.util.function.Supplier;

import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_DIALECT_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CALLER_TXN_NOT_SUSPENDED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNAVAILABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_QUERY_SPACE_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_TXN_TEMPLATE_MISSING;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNIT_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNIT_TXN_NOT_OPENED;

/**
 * The single transaction entry of one command (D5/M4/M9, design 01 §7.2, design 04 §4.1/§4.2).
 *
 * <p>It resolves the effective querySpace once, the dialect and the {@code supportDdlTransaction}
 * capability from the same {@code IJdbcTemplate} seam the SQL uses, and owns the two scopes of a
 * command:</p>
 *
 * <ul>
 *   <li>{@link #runSuspended(Supplier)}: an independent {@code runWithoutTransaction} scope. It
 *       asserts on entry that the querySpace has no registered/opened transaction, so a caller
 *       transaction that could not be suspended is a typed rejection instead of a silent join.</li>
 *   <li>{@link #runUnit(String, Supplier)}: on a DDL-transaction-capable dialect a
 *       {@code REQUIRES_NEW} unit that asserts the returned transaction is opened and forces a
 *       rollback for every {@code Throwable}; otherwise the unit is one suspended scope (no unit
 *       transaction is registered).</li>
 * </ul>
 *
 * <p>The effective querySpace is published into the context (and {@code QuerySpaceEnv}) so the
 * lock resource name, the ledger access, the txnGroup and the dialect resolution all use the
 * same value: a second normalization or a dynamic remap is a typed failure, never a second
 * source of truth.</p>
 */
public final class MigrationTransactionCoordinator {

    private final MigrationContext context;
    private final String effectiveQuerySpace;
    private final IJdbcTemplate jdbcTemplate;
    private final ITransactionTemplate transactionTemplate;
    /**
     * Resolved lazily, on first use inside the command's effective querySpace: resolving it in
     * the constructor would run before {@code QuerySpaceEnv.runWithQuerySpace} and could see a
     * dynamic remap.
     */
    private volatile IDialect dialect;

    private MigrationTransactionCoordinator(MigrationContext context, String effectiveQuerySpace,
                                            IJdbcTemplate jdbcTemplate,
                                            ITransactionTemplate transactionTemplate) {
        this.context = context;
        this.effectiveQuerySpace = effectiveQuerySpace;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Resolves the single entry of a command: effective querySpace, transaction template,
     * dialect and capability. The resolved querySpace/dialect are published into the context;
     * a context dialect whose name differs from the seam dialect is a typed rejection.
     */
    public static MigrationTransactionCoordinator create(MigrationContext context) {
        if (context == null) {
            throw new IllegalArgumentException("the migration context must not be null");
        }
        String querySpace = MigrationQuerySpaceOrder.normalize(context.getQuerySpace());

        IJdbcTemplate jdbcTemplate = context.getJdbcTemplate();
        if (jdbcTemplate == null) {
            throw new NopException(ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING)
                    .param(ARG_QUERY_SPACE, querySpace);
        }
        ITransactionTemplate transactionTemplate = jdbcTemplate.txn();
        if (transactionTemplate == null) {
            throw new NopException(ERR_DB_MIGRATION_TXN_TEMPLATE_MISSING)
                    .param(ARG_QUERY_SPACE, querySpace);
        }
        context.setQuerySpace(querySpace);
        return new MigrationTransactionCoordinator(context, querySpace, jdbcTemplate, transactionTemplate);
    }

    public String getEffectiveQuerySpace() {
        return effectiveQuerySpace;
    }

    public IJdbcTemplate getJdbcTemplate() {
        return jdbcTemplate;
    }

    public ITransactionTemplate getTransactionTemplate() {
        return transactionTemplate;
    }

    public IDialect getDialect() {
        IDialect resolved = dialect;
        if (resolved == null) {
            synchronized (this) {
                if (dialect == null) {
                    dialect = resolveDialect();
                }
                resolved = dialect;
            }
        }
        return resolved;
    }

    private IDialect resolveDialect() {
        IDialect resolved = jdbcTemplate.getDialectForQuerySpace(effectiveQuerySpace);
        if (resolved == null) {
            throw new NopException(ERR_DB_MIGRATION_DIALECT_UNAVAILABLE)
                    .param(ARG_QUERY_SPACE, effectiveQuerySpace);
        }
        IDialect contextDialect = context.getDialect();
        if (contextDialect != null && !resolved.getName().equals(contextDialect.getName())) {
            throw new NopException(ERR_DB_MIGRATION_DIALECT_MISMATCH)
                    .param(ARG_QUERY_SPACE, effectiveQuerySpace)
                    .param(ARG_EXPECTED, contextDialect.getName())
                    .param(ARG_ACTUAL, resolved.getName());
        }
        context.setDialect(resolved);
        return resolved;
    }

    /**
     * Whether the resolved dialect can roll back DDL in an explicit transaction. Only an explicit
     * {@code true} in the dialect features counts; a fragment or an unconfigured value is false.
     */
    public boolean isDdlTransactionSupported() {
        return getDialect().isSupportDdlTransaction();
    }

    /**
     * Runs the task in an independent {@code runWithoutTransaction} scope.
     *
     * <p>On entry the querySpace must have no registered/opened transaction: that is the proof
     * that a caller transaction was suspended (or never existed) and that the task's ledger
     * writes commit independently.</p>
     */
    public <T> T runSuspended(Supplier<T> task) {
        return transactionTemplate.runWithoutTransaction(effectiveQuerySpace, () -> {
            assertQuerySpaceIdentity();
            assertNoActiveTransaction();
            return task.get();
        });
    }

    /**
     * Runs one migration unit. On a DDL-transaction-capable dialect this is one
     * {@code REQUIRES_NEW} transaction: every {@code Throwable} of the unit marks the
     * transaction rollback-only and is rethrown, so a failure is never committed (including a
     * {@code notRollback} {@code NopException}). On a non-capable dialect the unit is one
     * suspended scope and registers no transaction.
     */
    public <T> T runUnit(String version, Supplier<T> task) {
        if (!isDdlTransactionSupported()) {
            return runSuspended(task);
        }
        return transactionTemplate.runInTransaction(effectiveQuerySpace, TransactionPropagation.REQUIRES_NEW,
                txn -> {
                    assertQuerySpaceIdentity();
                    requireOpened(version, txn);
                    try {
                        return task.get();
                    } catch (Throwable failure) {
                        txn.markRollbackOnly(failure);
                        throw forceRollback(version, failure);
                    }
                });
    }

    /**
     * Asserts that the dynamic querySpace remap is the identity for the effective querySpace
     * (D5/M4): a remap to another value would make the lock and the txnGroup address different
     * databases.
     */
    public void assertQuerySpaceIdentity() {
        String current = QuerySpaceEnv.getQuerySpaceOrDefault();
        if (!effectiveQuerySpace.equals(current)) {
            throw new NopException(ERR_DB_MIGRATION_QUERY_SPACE_MISMATCH)
                    .param(ARG_QUERY_SPACE, effectiveQuerySpace)
                    .param(ARG_ACTUAL, current)
                    .param(ARG_DETAIL, "the dynamic querySpace remap must be the identity for the command");
        }
    }

    private void assertNoActiveTransaction() {
        ITransaction registered = transactionTemplate.getRegisteredTransaction(effectiveQuerySpace);
        if (registered != null) {
            throw new NopException(ERR_DB_MIGRATION_CALLER_TXN_NOT_SUSPENDED)
                    .param(ARG_QUERY_SPACE, effectiveQuerySpace)
                    .param(ARG_STATE, registered.getTxnGroup())
                    .param(ARG_DETAIL, "a transaction is still registered in the suspended scope");
        }
        if (transactionTemplate.isTransactionOpened(effectiveQuerySpace)) {
            throw new NopException(ERR_DB_MIGRATION_CALLER_TXN_NOT_SUSPENDED)
                    .param(ARG_QUERY_SPACE, effectiveQuerySpace)
                    .param(ARG_DETAIL, "a transaction is still opened in the suspended scope");
        }
    }

    private void requireOpened(String version, ITransaction txn) {
        if (txn == null || !txn.isTransactionOpened()) {
            throw new NopException(ERR_DB_MIGRATION_UNIT_TXN_NOT_OPENED)
                    .param(ARG_VERSION, version)
                    .param(ARG_QUERY_SPACE, effectiveQuerySpace)
                    .param(ARG_STATE, txn == null ? null : String.valueOf(txn.isTransactionOpened()));
        }
    }

    /**
     * Returns the error the transaction template must see so it rolls back. A
     * {@code notRollback} {@code NopException} would otherwise be committed by
     * {@code TransactionTemplateImpl}; it is rethrown as-is because the transaction is already
     * marked rollback-only. An {@code Error} is not caught by the template at all, so it is
     * wrapped into a rollback-worthy migration error with the error as its cause.
     */
    private RuntimeException forceRollback(String version, Throwable failure) {
        if (failure instanceof Error) {
            return new NopException(ERR_DB_MIGRATION_UNIT_FAILED, failure)
                    .param(ARG_VERSION, version)
                    .param(ARG_QUERY_SPACE, effectiveQuerySpace)
                    .param(ARG_DETAIL, failure.toString());
        }
        if (failure instanceof RuntimeException) {
            return (RuntimeException) failure;
        }
        return new NopException(ERR_DB_MIGRATION_UNIT_FAILED, failure)
                .param(ARG_VERSION, version)
                .param(ARG_QUERY_SPACE, effectiveQuerySpace)
                .param(ARG_DETAIL, failure.toString());
    }

    /**
     * The dialect name is part of the lock/txnGroup identity evidence.
     */
    public String dialectName() {
        IDialect resolved = dialect;
        return resolved == null ? null : resolved.getName();
    }

    @Override
    public String toString() {
        return "MigrationTransactionCoordinator[querySpace=" + effectiveQuerySpace
                + ", dialect=" + dialectName() + "]";
    }
}
