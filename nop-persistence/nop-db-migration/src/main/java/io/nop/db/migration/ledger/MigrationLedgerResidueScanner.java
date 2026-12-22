package io.nop.db.migration.ledger;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static io.nop.db.migration.DbMigrationErrors.ARG_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_INCONSISTENT;

/**
 * Read-only residual scan of the migration ledger (plan Phase 1, design 04 §五).
 *
 * <p>It reads every history row and every change row, validates the state tokens against the
 * state machine ({@code R0}: an unknown token is a typed {@code LEDGER_INCONSISTENT}, never
 * "no residue" and never a {@code DIRTY} write) and returns the residual history rows
 * ({@code RUNNING} / {@code ROLLING_BACK} / {@code DIRTY}) with their attempt rows attached.
 * It creates no table and writes nothing.</p>
 */
public final class MigrationLedgerResidueScanner {

    private static final Comparator<NopDbMigrationChange> CHANGE_ORDER =
            Comparator.comparingInt(change -> change.getChangeOrder() == null ? -1 : change.getChangeOrder());

    private final MigrationLedgerStore store;

    public MigrationLedgerResidueScanner(MigrationLedgerStore store) {
        this.store = store;
    }

    public MigrationLedgerScan scan() {
        List<NopDbMigrationHistory> historyRows = store.loadAllHistory();
        // R0 first: a token the state machine does not know must never be filtered away as
        // "not a residue". Every history row is checked, not only the residual ones.
        for (NopDbMigrationHistory row : historyRows) {
            requireKnownHistoryState(row);
        }

        List<NopDbMigrationHistory> residueRows = new ArrayList<>();
        for (NopDbMigrationHistory row : historyRows) {
            if (isResidualState(row.getState())) {
                residueRows.add(row);
            }
        }

        List<NopDbMigrationChange> changeRows;
        try {
            changeRows = store.loadAllChanges();
        } catch (RuntimeException readFailure) {
            if (residueRows.isEmpty()) {
                // nothing is known to be residual: a failed read can not be reported as clean
                throw readFailure;
            }
            List<MigrationLedgerResidue> residues = new ArrayList<>();
            for (NopDbMigrationHistory row : residueRows) {
                residues.add(new MigrationLedgerResidue(row, Collections.emptyList(), Collections.emptyList()));
            }
            return new MigrationLedgerScan(residues, readFailure);
        }

        for (NopDbMigrationChange change : changeRows) {
            requireKnownChangeState(change);
        }

        Map<String, List<NopDbMigrationChange>> changesByVersion = new LinkedHashMap<>();
        for (NopDbMigrationChange change : changeRows) {
            changesByVersion.computeIfAbsent(change.getVersion(), key -> new ArrayList<>()).add(change);
        }

        List<MigrationLedgerResidue> residues = new ArrayList<>();
        for (NopDbMigrationHistory row : residueRows) {
            List<NopDbMigrationChange> attemptChanges = new ArrayList<>();
            List<NopDbMigrationChange> otherAttemptChanges = new ArrayList<>();
            for (NopDbMigrationChange change : changesByVersion.getOrDefault(row.getVersion(),
                    Collections.emptyList())) {
                if (Objects.equals(change.getAttempt(), row.getAttempt())) {
                    attemptChanges.add(change);
                } else {
                    otherAttemptChanges.add(change);
                }
            }
            attemptChanges.sort(CHANGE_ORDER);
            residues.add(new MigrationLedgerResidue(row, attemptChanges, otherAttemptChanges));
        }
        return new MigrationLedgerScan(residues, null);
    }

    public static boolean isResidualState(String state) {
        return LedgerStates.RUNNING.equals(state)
                || LedgerStates.ROLLING_BACK.equals(state)
                || LedgerStates.DIRTY.equals(state);
    }

    private static void requireKnownHistoryState(NopDbMigrationHistory row) {
        if (!LedgerStateMachine.isKnownHistoryState(row.getState())) {
            throw ledgerInconsistent(row.getVersion(), row.getAttempt(), null, row.getState(),
                    MigrationLedgerModel.HISTORY_TABLE_NAME,
                    row.getState() == null ? "the history row has no state token"
                            : "the history state token is not defined by the state machine");
        }
    }

    private static void requireKnownChangeState(NopDbMigrationChange change) {
        if (!LedgerStateMachine.isKnownChangeState(change.getState())) {
            throw ledgerInconsistent(change.getVersion(), change.getAttempt(), change.getChangeId(),
                    change.getState(), MigrationLedgerModel.CHANGE_TABLE_NAME,
                    change.getState() == null ? "the change row has no state token"
                            : "the change state token is not defined by the state machine");
        }
    }

    private static NopException ledgerInconsistent(String version, Integer attempt, String changeId,
                                                   String state, String tableName, String detail) {
        return new NopException(ERR_DB_MIGRATION_LEDGER_INCONSISTENT)
                .param(ARG_VERSION, version)
                .param(ARG_ATTEMPT, attempt)
                .param(ARG_CHANGE_ID, changeId)
                .param(ARG_STATE, state)
                .param(ARG_TABLE_NAME, tableName)
                .param(ARG_DETAIL, detail);
    }
}
