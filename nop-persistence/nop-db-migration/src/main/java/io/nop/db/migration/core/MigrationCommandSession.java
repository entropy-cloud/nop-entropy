/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.IMigrationHistoryView;
import io.nop.db.migration.api.IBeforeImageProvider;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStateMachine;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.orm.IOrmTemplate;

/**
 * The per-command session that owns the before-image evidence of one migration command
 * (plan D5/D7/B1).
 *
 * <p>It is created once per command from that command's ledger store and ORM runtime. The
 * provider it creates is therefore a command object, not an engine singleton: there is no
 * public setter and no shared mutable field. Every consumer of the command
 * ({@link FailureDisposition}, {@link MigrationRecoveryGate}, {@link MigrationRecovery},
 * the rollback inverse resolution and the apply-time capturer) reads the same provider
 * from this session.</p>
 *
 * <p>The ORM template may be {@code null}: the entry point then has no ORM runtime and a
 * DATA capture becomes a typed {@code NOT_CAPTURED}, never a query against the current
 * database.</p>
 */
public final class MigrationCommandSession implements IMigrationHistoryView {

    private final MigrationLedgerStore ledgerStore;
    private final IOrmTemplate ormTemplate;
    private final IBeforeImageProvider beforeImageProvider;
    private final BeforeImageCapturePolicy capturePolicy;
    private final BeforeImageLimits captureLimits;

    public MigrationCommandSession(MigrationContext context, MigrationLedgerStore ledgerStore) {
        this(context, ledgerStore, null);
    }

    /**
     * Test/assembly entry with an explicit provider. The provider must belong to the same
     * command (same ledger store); it is never a shared singleton.
     */
    MigrationCommandSession(MigrationContext context, MigrationLedgerStore ledgerStore,
                            IBeforeImageProvider beforeImageProvider) {
        if (ledgerStore == null) {
            throw new IllegalArgumentException("the ledger store must not be null");
        }
        this.ledgerStore = ledgerStore;
        this.ormTemplate = context == null ? null : context.getOrmTemplate();
        // the provider is based on this command's ledger store and ORM runtime only
        this.beforeImageProvider = beforeImageProvider != null
                ? beforeImageProvider : new LedgerBeforeImageProvider(ledgerStore);
        this.capturePolicy = context == null
                ? BeforeImageCapturePolicy.DESTRUCTIVE : context.getCaptureBeforeImage();
        this.captureLimits = context == null
                ? new BeforeImageLimits(BeforeImageLimits.DEFAULT_MAX_ROWS,
                BeforeImageLimits.DEFAULT_MAX_BYTES, BeforeImageLimits.DEFAULT_MAX_BYTES)
                : context.getBeforeImageLimits();
    }

    public MigrationLedgerStore getLedgerStore() {
        return ledgerStore;
    }

    /** The ORM runtime of the command, or {@code null} when the entry point has none. */
    public IOrmTemplate getOrmTemplate() {
        return ormTemplate;
    }

    public IBeforeImageProvider getBeforeImageProvider() {
        return beforeImageProvider;
    }

    public BeforeImageCapturePolicy getCapturePolicy() {
        return capturePolicy;
    }

    public BeforeImageLimits getCaptureLimits() {
        return captureLimits;
    }

    // ------------------------------------------------------------------
    // read-only history view (D8): the only ledger surface a precondition
    // checker may see. No ledger entity type is exposed to it.
    // ------------------------------------------------------------------

    @Override
    public boolean hasHistory(String version) {
        return ledgerStore.loadHistory(version) != null;
    }

    @Override
    public String getHistoryState(String version) {
        NopDbMigrationHistory row = ledgerStore.loadHistory(version);
        if (row == null) {
            return null;
        }
        // an unknown token is a typed failure, never "not applied"
        LedgerStateMachine.requireKnownHistoryState(row.getState(), MigrationLedgerModel.HISTORY_TABLE_NAME);
        return row.getState();
    }

    @Override
    public boolean isApplied(String version) {
        return LedgerStates.isApplied(getHistoryState(version));
    }

    @Override
    public String toString() {
        // no store identity and no content: a session is described by its policy only
        return "MigrationCommandSession{capturePolicy=" + capturePolicy
                + ", orm=" + (ormTemplate != null) + '}';
    }
}
