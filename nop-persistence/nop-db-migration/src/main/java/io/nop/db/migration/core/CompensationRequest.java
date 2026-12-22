/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.api.IBeforeImageProvider;
import io.nop.db.migration.ledger.MigrationLedgerResidue;
import io.nop.db.migration.model.DbMigrationModel;

import java.util.Objects;

/**
 * One compensation intent (plan D3/D5/D6): exactly one forward APPLY attempt of exactly one
 * migration.
 *
 * <p>The request never names a range of versions: the compensator works on one history row
 * and never crosses into an earlier migration. The destructive permission is the effective
 * value (context policy OR the explicit repair request bit), decided by the caller.</p>
 */
public final class CompensationRequest {

    public enum Trigger {
        /** {@code repair --compensate}: the history row is {@code DIRTY} and stays so while running. */
        REPAIR,
        /** Automatic failure disposition of a non-transactional unit: the history row is {@code RUNNING}. */
        AUTOMATIC
    }

    private final DbMigrationModel migration;
    private final MigrationLedgerResidue residue;
    private final int applyAttempt;
    private final boolean allowDestructive;
    private final IBeforeImageProvider beforeImageProvider;
    private final Trigger trigger;

    public CompensationRequest(DbMigrationModel migration, MigrationLedgerResidue residue,
                               int applyAttempt, boolean allowDestructive,
                               IBeforeImageProvider beforeImageProvider, Trigger trigger) {
        this.migration = Objects.requireNonNull(migration, "migration");
        this.residue = Objects.requireNonNull(residue, "residue");
        this.applyAttempt = applyAttempt;
        this.allowDestructive = allowDestructive;
        this.beforeImageProvider = beforeImageProvider;
        this.trigger = trigger == null ? Trigger.REPAIR : trigger;
    }

    public static CompensationRequest forRepair(DbMigrationModel migration, MigrationLedgerResidue residue,
                                                int applyAttempt, boolean allowDestructive,
                                                IBeforeImageProvider beforeImageProvider) {
        return new CompensationRequest(migration, residue, applyAttempt, allowDestructive,
                beforeImageProvider, Trigger.REPAIR);
    }

    public DbMigrationModel getMigration() {
        return migration;
    }

    public MigrationLedgerResidue getResidue() {
        return residue;
    }

    public String getVersion() {
        return migration.getVersion();
    }

    /** The forward APPLY attempt whose successful prefix is compensated. */
    public int getApplyAttempt() {
        return applyAttempt;
    }

    /** The effective destructive-rollback permission (context OR explicit request). */
    public boolean isAllowDestructive() {
        return allowDestructive;
    }

    public IBeforeImageProvider getBeforeImageProvider() {
        return beforeImageProvider;
    }

    public Trigger getTrigger() {
        return trigger;
    }

    public boolean isRepair() {
        return trigger == Trigger.REPAIR;
    }
}
