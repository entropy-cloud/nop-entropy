/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import io.nop.api.core.exceptions.NopException;
import picocli.CommandLine;

import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_COMPENSATION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;

/**
 * Deterministic process exit codes of the {@code db-migration} commands (plan D4/M7).
 *
 * <p>{@code 0} success, {@code 1} any other failure, {@code 2} usage error (handled by
 * picocli itself) and {@code 3} "needs a human repair". The mapping is explicit: it does
 * not rely on the default {@code ErrorCode} status ({@code -1}) nor on the generic
 * {@code NopExitCodeExceptionMapper}.</p>
 */
public final class DbMigrationExitCodes {

    public static final int SUCCESS = 0;
    public static final int FAILURE = 1;
    public static final int USAGE = CommandLine.ExitCode.USAGE;
    public static final int REPAIR_REQUIRED = 3;

    /**
     * The error codes that require a human repair. A code is added here only when the
     * ledger is left in a state the next command can not resolve by itself.
     */
    private static final Set<String> REPAIR_REQUIRED_ERRORS = Set.of(
            ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(),
            ERR_DB_MIGRATION_COMPENSATION_FAILED.getErrorCode());

    private DbMigrationExitCodes() {
    }

    /**
     * Maps a command failure to the process exit code.
     */
    public static int exitCodeFor(Throwable error) {
        String errorCode = errorCodeOf(error);
        if (errorCode != null && REPAIR_REQUIRED_ERRORS.contains(errorCode)) {
            return REPAIR_REQUIRED;
        }
        return FAILURE;
    }

    /**
     * The first {@link NopException} error code of the cause chain, or {@code null}.
     */
    public static String errorCodeOf(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof NopException) {
                return ((NopException) current).getErrorCode();
            }
            current = current.getCause();
        }
        return null;
    }

    /**
     * Merges two exit codes, keeping the most severe one: a repair-required outcome is
     * never downgraded to a generic failure by a later querySpace.
     */
    public static int merge(int current, int next) {
        if (current == REPAIR_REQUIRED || next == REPAIR_REQUIRED) {
            return REPAIR_REQUIRED;
        }
        return current == SUCCESS ? next : current;
    }
}
