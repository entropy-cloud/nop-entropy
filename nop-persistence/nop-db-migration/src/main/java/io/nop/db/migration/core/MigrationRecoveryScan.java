package io.nop.db.migration.core;

import io.nop.db.migration.ledger.MigrationLedgerResidue;
import io.nop.db.migration.ledger.MigrationLedgerScan;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Working state of the recovery gate for one command: the residual rows of the ledger scan,
 * ordered by migration version, the repair options generated so far for each residue, and the
 * failures of the read-only enrichment.
 *
 * <p>The repair options are generated in two stages (plan D1/F2): the ledger-derivable
 * options during {@link MigrationRecoveryGate#scan()}, the model/guard-dependent refinements
 * during {@link MigrationRecoveryGate#enrich(MigrationRecoveryScan, List, MigrationContext)}.
 * Nothing here writes to the ledger or executes a migration.</p>
 */
public final class MigrationRecoveryScan {

    private final MigrationLedgerScan ledgerScan;
    private final List<MigrationLedgerResidue> residues;
    private final Map<String, RepairOptions> optionsByVersion = new LinkedHashMap<>();
    private final Map<String, MigrationRecoveryDecision> decisionsByVersion = new LinkedHashMap<>();
    private final List<RuntimeException> enrichmentFailures = new ArrayList<>();

    public MigrationRecoveryScan(MigrationLedgerScan ledgerScan) {
        this.ledgerScan = ledgerScan;
        List<MigrationLedgerResidue> ordered = new ArrayList<>(ledgerScan.getResidues());
        ordered.sort((left, right) ->
                MigrationVersionComparator.compareVersions(left.getVersion(), right.getVersion()));
        this.residues = Collections.unmodifiableList(ordered);
    }

    public MigrationLedgerScan getLedgerScan() {
        return ledgerScan;
    }

    public List<MigrationLedgerResidue> getResidues() {
        return residues;
    }

    public boolean hasResidues() {
        return !residues.isEmpty();
    }

    public MigrationLedgerResidue getFirstResidue() {
        return residues.isEmpty() ? null : residues.get(0);
    }

    public RepairOptions getOptions(String version) {
        return optionsByVersion.get(version);
    }

    public void setOptions(String version, RepairOptions options) {
        optionsByVersion.put(version, options);
    }

    /**
     * The decision table result of one residue, or {@code null} when the read-only
     * classification could not run (for example because the model scan failed).
     */
    public MigrationRecoveryDecision getDecision(String version) {
        return decisionsByVersion.get(version);
    }

    public void setDecision(String version, MigrationRecoveryDecision decision) {
        decisionsByVersion.put(version, decision);
    }

    /**
     * The failure of the change-row read, or {@code null}. A non-null value never means "no
     * residue": the blocking conclusion is already fixed by the history rows.
     */
    public RuntimeException getScanFailure() {
        return ledgerScan.getScanFailure();
    }

    public void recordEnrichmentFailure(RuntimeException failure) {
        enrichmentFailures.add(failure);
    }

    public List<RuntimeException> getEnrichmentFailures() {
        return Collections.unmodifiableList(enrichmentFailures);
    }
}
