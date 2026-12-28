/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The problem vocabulary of {@code validate} (plan D1, design 04 §7.1).
 *
 * <p>The declaration order is the single priority order: state problems first, then the
 * checksum problems, then everything else. It is used both for the display order of the
 * problems of one version and for the action priority (the action of the first problem of a
 * version is the primary action). There is no second ordering.</p>
 *
 * <p>Thirteen tokens are the design codes of design 04 §7.1; {@link #CHECKSUM_UNKNOWN} is a
 * non-design extension adjudicated by the lead (2026-12-23) and is explicitly marked as
 * such: it is not part of the design code table.</p>
 */
public enum MigrationProblemCode {

    // ---- state problems (residue / terminal states) ----
    RUNNING_MIGRATION(MigrationProblem.Severity.ERROR, MigrationProblem.Source.LEDGER,
            "The migration is in a running state (RUNNING or ROLLING_BACK)"),
    DIRTY_MIGRATION(MigrationProblem.Severity.ERROR, MigrationProblem.Source.LEDGER,
            "The migration is dirty and needs an explicit repair"),
    FAILED_MIGRATION(MigrationProblem.Severity.ERROR, MigrationProblem.Source.LEDGER,
            "The migration failed and needs an explicit repair"),

    // ---- checksum problems ----
    CHECKSUM_MISMATCH(MigrationProblem.Severity.ERROR, MigrationProblem.Source.LEDGER,
            "The stored checksum of the migration does not match its current content"),
    UNSUPPORTED_CHECKSUM_VERSION(MigrationProblem.Severity.ERROR, MigrationProblem.Source.LEDGER,
            "The checksum version stored in the ledger is not supported"),
    CHECKSUM_UNKNOWN(MigrationProblem.Severity.WARN, MigrationProblem.Source.LEDGER,
            "The stored checksum can not be recomputed (legacy checksum)"),

    // ---- other problems ----
    MISSING_MIGRATION(MigrationProblem.Severity.ERROR, MigrationProblem.Source.LEDGER,
            "The ledger contains a migration that no migration file defines"),
    DUPLICATE_VERSION(MigrationProblem.Severity.ERROR, MigrationProblem.Source.MODEL,
            "The migration version is defined more than once"),
    OUT_OF_ORDER(MigrationProblem.Severity.ERROR, MigrationProblem.Source.MODEL,
            "The migration is out of order: a higher version is already applied"),
    DIALECT_UNSUPPORTED(MigrationProblem.Severity.ERROR, MigrationProblem.Source.MODEL,
            "The migration can not be rendered for the target dialect"),
    LEDGER_SCHEMA_MISMATCH(MigrationProblem.Severity.ERROR, MigrationProblem.Source.LEDGER,
            "The migration ledger schema does not match the expected model"),
    EXISTING_SCHEMA_WITHOUT_LEDGER(MigrationProblem.Severity.WARN, MigrationProblem.Source.LEDGER,
            "The database schema already contains migration tables but the ledger is empty"),
    BASELINE_MISMATCH(MigrationProblem.Severity.ERROR, MigrationProblem.Source.LEDGER,
            "An applied migration is below the effective baseline"),
    ROLLBACK_IMPOSSIBLE(MigrationProblem.Severity.WARN, MigrationProblem.Source.MODEL,
            "The migration contains a change without an inverse operation"),
    SOURCE_FINGERPRINT_MISMATCH(MigrationProblem.Severity.ERROR, MigrationProblem.Source.LEDGER,
            "The recorded fingerprint of an external source file does not match its current content");

    private final MigrationProblem.Severity severity;
    private final MigrationProblem.Source source;
    private final String message;

    MigrationProblemCode(MigrationProblem.Severity severity, MigrationProblem.Source source,
                         String message) {
        this.severity = severity;
        this.source = source;
        this.message = message;
    }

    /** The base severity; {@link #OUT_OF_ORDER} is policy dependent, see {@link #severityFor}. */
    public MigrationProblem.Severity getSeverity() {
        return severity;
    }

    /** The evidence source of this problem. */
    public MigrationProblem.Source getSource() {
        return source;
    }

    /** The stable English message; the per-version specifics live in the detail. */
    public String getMessage() {
        return message;
    }

    /**
     * The severity under the effective out-of-order policy: {@code fail} is an ERROR, while
     * {@code ignore} and {@code execute} only warn (the policy was explicitly chosen).
     */
    public MigrationProblem.Severity severityFor(MigrationOutOfOrderPolicy policy) {
        if (this != OUT_OF_ORDER) {
            return severity;
        }
        return policy != null && policy.isFail()
                ? MigrationProblem.Severity.ERROR : MigrationProblem.Severity.WARN;
    }

    /**
     * Whether this code describes a residual ledger row whose repair options come from the
     * recovery gate.
     */
    public boolean isResidue() {
        return this == RUNNING_MIGRATION || this == DIRTY_MIGRATION || this == FAILED_MIGRATION;
    }

    /** All codes in declaration (priority) order. */
    public static List<MigrationProblemCode> ordered() {
        return Collections.unmodifiableList(new ArrayList<>(List.of(values())));
    }
}
