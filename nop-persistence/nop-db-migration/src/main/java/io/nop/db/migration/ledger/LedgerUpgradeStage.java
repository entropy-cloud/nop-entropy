package io.nop.db.migration.ledger;

import io.nop.api.core.exceptions.NopException;

import static io.nop.db.migration.DbMigrationErrors.ARG_STAGE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_UPGRADE_STATE_INVALID;

/**
 * Stages of the staged, re-entrant upgrade of a v1 ledger into the v2 ledger
 * (D6, design 04 §7.7).
 *
 * <p>The stage stored in the marker is the last completed stage. Each stage has
 * one idempotent action that is re-run after a crash; a stage never depends on
 * the previous invocation having completed its marker write.</p>
 */
public enum LedgerUpgradeStage {
    /** The v1 source shape was detected and recorded. */
    DETECTED,
    /** The v1 history table was renamed to {@code <table>_v1}. */
    RENAMED,
    /** The v2 history + change tables were created (or already existed). */
    CREATED,
    /** The v1 rows were imported row by row (idempotent). */
    IMPORTED,
    /** Source row count equals mapped row count, no unmapped row remains. */
    VERIFIED,
    /** The upgrade is complete; the marker stays for audit until cleanup. */
    DONE;

    public static LedgerUpgradeStage parse(String stage) {
        if (stage != null) {
            for (LedgerUpgradeStage value : values()) {
                if (value.name().equals(stage)) {
                    return value;
                }
            }
        }
        throw new NopException(ERR_DB_MIGRATION_LEDGER_UPGRADE_STATE_INVALID)
                .param(ARG_STAGE, stage);
    }

    public boolean isDone() {
        return this == DONE;
    }
}
