package io.nop.db.migration.ledger;

/**
 * Options of one {@code upgrade-ledger} engine operation (D13: the CLI
 * subcommand belongs to WI9, this WI delivers the engine operation and the
 * dry-run / cleanup semantics).
 */
public class LedgerUpgradeOptions {
    /** The default stage-boundary callback: nothing to check. */
    public static final Runnable NOOP_BOUNDARY_CHECK = () -> {
    };

    private static final LedgerUpgradeOptions DEFAULT = new LedgerUpgradeOptions(false, false);
    private static final LedgerUpgradeOptions DRY_RUN = new LedgerUpgradeOptions(true, false);
    private static final LedgerUpgradeOptions CLEANUP = new LedgerUpgradeOptions(false, true);
    private static final LedgerUpgradeOptions DRY_RUN_CLEANUP = new LedgerUpgradeOptions(true, true);

    private final boolean dryRun;
    private final boolean cleanup;
    private final Runnable boundaryCheck;

    public LedgerUpgradeOptions(boolean dryRun, boolean cleanup) {
        this(dryRun, cleanup, NOOP_BOUNDARY_CHECK);
    }

    /**
     * @param boundaryCheck called before every upgrade stage; it must throw
     *                      {@code LOCK_LOST} when the command lease is no longer held. The
     *                      engine passes the check of its command lock, so a lease lost
     *                      between two stages aborts before the next marker write.
     */
    public LedgerUpgradeOptions(boolean dryRun, boolean cleanup, Runnable boundaryCheck) {
        this.dryRun = dryRun;
        this.cleanup = cleanup;
        this.boundaryCheck = boundaryCheck == null ? NOOP_BOUNDARY_CHECK : boundaryCheck;
    }

    public static LedgerUpgradeOptions defaults() {
        return DEFAULT;
    }

    public static LedgerUpgradeOptions dryRun() {
        return DRY_RUN;
    }

    public static LedgerUpgradeOptions cleanup() {
        return CLEANUP;
    }

    public static LedgerUpgradeOptions dryRunCleanup() {
        return DRY_RUN_CLEANUP;
    }

    public boolean isDryRun() {
        return dryRun;
    }

    public boolean isCleanup() {
        return cleanup;
    }

    public Runnable getBoundaryCheck() {
        return boundaryCheck;
    }

    /**
     * Returns a copy of these options with the given stage-boundary check; a null check
     * restores the no-op default.
     */
    public LedgerUpgradeOptions withBoundaryCheck(Runnable check) {
        return new LedgerUpgradeOptions(dryRun, cleanup, check);
    }
}
