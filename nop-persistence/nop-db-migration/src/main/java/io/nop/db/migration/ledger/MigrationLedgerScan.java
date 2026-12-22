package io.nop.db.migration.ledger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Result of the read-only residual scan: the residual history rows of the ledger (each with
 * its change rows) plus the optional failure of the change-row read.
 *
 * <p>A scan failure never turns a known residue into "clean": when the history rows already
 * contain a residue, the failure is recorded here and the caller still blocks on that
 * residue (plan F2). When no residue exists, the read failure is propagated by the scanner
 * instead, because "clean" would then be an unproven assumption.</p>
 */
public final class MigrationLedgerScan {

    private final List<MigrationLedgerResidue> residues;
    private final RuntimeException scanFailure;

    public MigrationLedgerScan(List<MigrationLedgerResidue> residues, RuntimeException scanFailure) {
        this.residues = Collections.unmodifiableList(new ArrayList<>(residues));
        this.scanFailure = scanFailure;
    }

    public static MigrationLedgerScan empty() {
        return new MigrationLedgerScan(Collections.emptyList(), null);
    }

    public List<MigrationLedgerResidue> getResidues() {
        return residues;
    }

    public boolean hasResidues() {
        return !residues.isEmpty();
    }

    public boolean hasDirty() {
        for (MigrationLedgerResidue residue : residues) {
            if (LedgerStates.DIRTY.equals(residue.getState())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The failure of the change-row read, or {@code null}. It exists only when a residue was
     * already found; it enriches the blocking error, it never changes the blocking conclusion.
     */
    public RuntimeException getScanFailure() {
        return scanFailure;
    }
}
