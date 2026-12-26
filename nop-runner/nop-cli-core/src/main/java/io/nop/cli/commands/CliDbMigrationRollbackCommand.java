/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationJson;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.core.RollbackPlan;
import io.nop.db.migration.core.RollbackSelection;
import picocli.CommandLine;

import java.util.concurrent.Callable;

/**
 * {@code db-migration rollback}: rolls back the versions selected by exactly one of
 * {@code --to V}, {@code --count N}, {@code --last} or the compatible {@code --version V},
 * optionally as a read-only preview ({@code --dry-run}, plan D8/D11).
 *
 * <p>The command is a thin adapter: it only checks the parameter shape (exactly one
 * selector, {@code --count N >= 1}, exit code 2) and delegates the selection, the state
 * gate, the precheck and the rollback runs to the engine (semantic errors, exit code 1).</p>
 *
 * <p>{@code --fake --version V [--confirm]} is the marker-cancelling variant (plan D9): it
 * accepts no other selector and no {@code --dry-run} / {@code --allow-destructive-rollback},
 * and it delegates the version lookup and the reverse gate to the engine. Cancelling a
 * {@code SUCCEEDED+fake} row requires {@code --confirm}; a non-baseline {@code MARKED_RAN}
 * row does not.</p>
 */
@CommandLine.Command(name = "rollback", mixinStandardHelpOptions = true,
        description = "Roll back applied migrations (--to V | --count N | --last | --version V) [--dry-run]")
public class CliDbMigrationRollbackCommand extends AbstractDbMigrationCommand implements Callable<Integer> {

    @CommandLine.Option(names = "--version", paramLabel = "V",
            description = "Single version to roll back (compatible alias): it must be the latest "
                    + "applied version, or a resumable rollback attempt of it")
    protected String version;

    @CommandLine.Option(names = "--to", paramLabel = "V",
            description = "Roll back every applied version strictly above V (V stays untouched)")
    protected String to;

    @CommandLine.Option(names = "--count", paramLabel = "N",
            description = "Roll back the newest N applied versions")
    protected Integer count;

    @CommandLine.Option(names = "--last", description = "Roll back the newest applied version")
    protected boolean last;

    @CommandLine.Option(names = "--dry-run",
            description = "Print the inverse plan without executing it and without writing the ledger")
    protected boolean dryRun;

    @CommandLine.Option(names = "--fake",
            description = "Cancel a fake applied marker without executing an inverse operation "
                    + "(requires --version V)")
    protected boolean fake;

    @CommandLine.Option(names = "--confirm",
            description = "Confirm cancelling a SUCCEEDED+fake row")
    protected boolean confirm;

    @CommandLine.Option(names = "--json",
            description = "Print one JSON document line per querySpace (plan D6/M5)")
    protected boolean json;

    @Override
    public Integer call() {
        if (fake) {
            if (version == null || to != null || count != null || last
                    || dryRun || options.getAllowDestructiveRollback() != null) {
                err.println("[db-migration] rollback --fake accepts only --version V [--confirm]: "
                        + "it cancels a ledger marker and executes no inverse operation");
                return CommandLine.ExitCode.USAGE;
            }
        } else if (confirm) {
            err.println("[db-migration] --confirm is only valid with --fake");
            return CommandLine.ExitCode.USAGE;
        }
        RollbackSelection selection = selection();
        if (selection == null) {
            return CommandLine.ExitCode.USAGE;
        }
        if (json) {
            startJson("rollback", dryRun ? MigrationJson.MODE_ROLLBACK_DRY_RUN
                    : MigrationJson.MODE_ROLLBACK);
        }
        return run(() -> {
            if (!prepare()) {
                return DbMigrationExitCodes.FAILURE;
            }
            return runForQuerySpaces(querySpace -> {
                MigrationContext context = newContext(querySpace);
                if (fake) {
                    context.setFake(true);
                    context.setFakeConfirmed(confirm);
                    MigrationResult result = engine().rollback(version, context);
                    boolean success = result != null && result.isSuccess();
                    int exitCode = success ? DbMigrationExitCodes.SUCCESS : DbMigrationExitCodes.FAILURE;
                    printResult(querySpace, result, exitCode);
                    return exitCode;
                }
                if (dryRun) {
                    RollbackPlan plan = engine().planRollback(selection, context);
                    int exitCode = plan.isExecutable()
                            ? DbMigrationExitCodes.SUCCESS : DbMigrationExitCodes.FAILURE;
                    printPlan(querySpace, plan, exitCode);
                    return exitCode;
                }
                MigrationResult result = engine().rollback(selection, context);
                boolean success = result != null && result.isSuccess();
                int exitCode = success ? DbMigrationExitCodes.SUCCESS : DbMigrationExitCodes.FAILURE;
                printResult(querySpace, result, exitCode);
                return exitCode;
            });
        });
    }

    /**
     * The one selector of the invocation, or {@code null} after printing a usage error
     * (picocli exits with code 2 for a rejected parameter shape).
     */
    private RollbackSelection selection() {
        int given = (version == null ? 0 : 1) + (to == null ? 0 : 1)
                + (count == null ? 0 : 1) + (last ? 1 : 0);
        if (given != 1) {
            err.println("[db-migration] rollback requires exactly one selector: "
                    + "--to V | --count N | --last | --version V (given " + given + ")");
            return null;
        }
        if (count != null && count < 1) {
            err.println("[db-migration] --count must be at least 1 (given " + count + ")");
            return null;
        }
        if (version != null) {
            return RollbackSelection.version(version);
        }
        if (to != null) {
            return RollbackSelection.to(to);
        }
        if (count != null) {
            return RollbackSelection.count(count);
        }
        return RollbackSelection.last();
    }

    private void printPlan(String querySpace, RollbackPlan plan, int exitCode) {
        if (json) {
            // rollback --dry-run --json reuses the RollbackPlan model (M5)
            out.println(plan.toJson(querySpace, exitCode));
            return;
        }
        out.println("[db-migration] querySpace=" + querySpace + " dry-run=true");
        for (String note : plan.getNotes()) {
            out.println("[db-migration]   note: " + note);
        }
        for (RollbackPlan.Entry entry : plan.getEntries()) {
            out.println("[db-migration]   version=" + entry.getVersion()
                    + (entry.getPosition() == null ? "" : " position=" + entry.getPosition())
                    + " forward=" + entry.getForwardChangeId() + "/" + entry.getForwardChangeType()
                    + " state=" + entry.getForwardState()
                    + " inverse=" + entry.getInverseChangeId() + "/" + entry.getInverseChangeType()
                    + " destructive=" + entry.isDestructive()
                    + (entry.getBeforeImageStatus() == null
                    ? "" : " beforeImage=" + entry.getBeforeImageStatus())
                    + (entry.getProblem() == null ? "" : " PROBLEM: " + entry.getProblem()));
        }
        for (String finding : plan.getFindings()) {
            out.println("[db-migration]   finding: " + finding);
        }
        out.println("[db-migration] executable=" + plan.isExecutable());
    }

    @Override
    protected void printResult(String querySpace, MigrationResult result, int exitCode) {
        if (json) {
            if (result == null) {
                printJsonFailure(querySpace, DbMigrationExitCodes.FAILURE,
                        "DB_MIGRATION_EXECUTION_FAILED", "no result returned");
                return;
            }
            if (!result.isSuccess()) {
                printJsonFailure(querySpace, result);
                return;
            }
            out.println(result.toJson(querySpace, "rollback", MigrationJson.MODE_ROLLBACK,
                    exitCode, jsonZone));
            return;
        }
        super.printResult(querySpace, result, exitCode);
    }
}
