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
import io.nop.db.migration.core.MigrationPlanResult;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.core.MigrationSqlPreview;
import picocli.CommandLine;

import java.util.concurrent.Callable;

/**
 * {@code db-migration migrate}: applies every pending migration of every querySpace.
 *
 * <p>{@code --allow-existing} is the explicit takeover switch of an already populated schema
 * without a ledger (plan D6). It only skips the protection: it writes no baseline row.
 * {@code --out-of-order} overrides the configured out-of-order policy for this command
 * (plan D7/F15): it is declared here and on {@code validate} only, never in the shared mixin.
 * {@code --fake --version V} writes one fake applied row without executing SQL (plan D9):
 * the version is explicit (no target mechanism) and {@code --version} without
 * {@code --fake} is a usage error. {@code --dry-run} runs the lock-precise preview (plan D4):
 * it takes the whole-command lock, mirrors the execution judgements read-only and writes
 * nothing; {@code --sql} is only valid together with {@code --dry-run} and {@code --fake}
 * is mutually exclusive with {@code --dry-run} (plan D11/m6). {@code --target} belongs to a
 * later work item and is not registered.</p>
 */
@CommandLine.Command(name = "migrate", mixinStandardHelpOptions = true,
        description = "Apply every pending migration")
public class CliDbMigrationMigrateCommand extends AbstractDbMigrationCommand implements Callable<Integer> {

    @CommandLine.Option(names = "--allow-existing",
            description = "Run on a database whose schema already exists but whose ledger does not "
                    + "(explicit takeover; no baseline row is written)")
    protected boolean allowExisting;

    @CommandLine.Option(names = "--out-of-order", paramLabel = "MODE",
            description = "Out-of-order policy for this command: fail (default), ignore or execute")
    protected String outOfOrder;

    @CommandLine.Option(names = "--fake",
            description = "Write the applied ledger marker without executing SQL (requires --version)")
    protected boolean fake;

    @CommandLine.Option(names = "--version", paramLabel = "V",
            description = "Explicit migration version of --fake (never a target selector)")
    protected String version;

    @CommandLine.Option(names = "--dry-run",
            description = "Preview what migrate would do, inside the command lock, without "
                    + "writing anything (plan D4)")
    protected boolean dryRun;

    @CommandLine.Option(names = "--sql",
            description = "Include the rendered statements (only valid with --dry-run)")
    protected boolean sql;

    @CommandLine.Option(names = "--json",
            description = "Print one JSON document line per querySpace (plan D6)")
    protected boolean json;

    @Override
    public Integer call() {
        if (fake && (version == null || version.trim().isEmpty())) {
            err.println("[db-migration] migrate --fake requires an explicit --version V "
                    + "(there is no implicit target)");
            return CommandLine.ExitCode.USAGE;
        }
        if (!fake && version != null) {
            err.println("[db-migration] migrate --version V is only valid with --fake");
            return CommandLine.ExitCode.USAGE;
        }
        if (dryRun && fake) {
            err.println("[db-migration] migrate --fake and migrate --dry-run are mutually "
                    + "exclusive: a fake run writes one ledger row, a dry-run writes nothing");
            return CommandLine.ExitCode.USAGE;
        }
        if (sql && !dryRun) {
            err.println("[db-migration] migrate --sql is only valid together with --dry-run "
                    + "(a real execution has no preview)");
            return CommandLine.ExitCode.USAGE;
        }
        return run(() -> {
            if (json) {
                startJson("migrate", dryRun ? MigrationJson.MODE_DRY_RUN : MigrationJson.MODE_APPLY);
            }
            if (!prepare()) {
                return DbMigrationExitCodes.FAILURE;
            }
            if (outOfOrder != null) {
                entryConfig().setOutOfOrder(outOfOrder);
            }
            if (dryRun) {
                return runForQuerySpaces(querySpace -> {
                    MigrationContext context = newContext(querySpace);
                    context.setAllowExisting(allowExisting);
                    context.setDryRun(true);
                    context.setSqlPreview(sql);
                    MigrationPlanResult plan = engine().migrateDryRun(context);
                    int exitCode = CliDbMigrationValidateCommand.exitCodeOf(plan.getValidation());
                    if (plan.hasPreviewProblems()) {
                        // a unit failure (render failure, guard conflict) fails the command
                        exitCode = DbMigrationExitCodes.merge(exitCode, DbMigrationExitCodes.FAILURE);
                    }
                    printDryRun(querySpace, plan, exitCode);
                    return exitCode;
                });
            }
            return runForQuerySpaces(querySpace -> {
                MigrationContext context = newContext(querySpace);
                context.setAllowExisting(allowExisting);
                if (fake) {
                    context.setFake(true);
                    context.setFakeVersion(version);
                }
                MigrationResult result = engine().migrate(context);
                boolean success = result != null && result.isSuccess();
                int exitCode = success ? DbMigrationExitCodes.SUCCESS : DbMigrationExitCodes.FAILURE;
                printResult(querySpace, result, exitCode);
                return exitCode;
            });
        });
    }

    private void printDryRun(String querySpace, MigrationPlanResult plan, int exitCode) {
        if (json) {
            // the same document shape as plan, distinguished by command + mode (D6)
            out.println(plan.toJson("migrate", MigrationJson.MODE_DRY_RUN, exitCode, jsonZone));
            return;
        }
        out.println("[db-migration] querySpace=" + querySpace + " migrate --dry-run");
        for (String line : plan.toText().split("\n")) {
            out.println("[db-migration] " + line);
        }
        if (plan.getValidation() != null && !plan.getValidation().isClean()) {
            for (String line : plan.getValidation().toText().split("\n")) {
                out.println("[db-migration] " + line);
            }
        }
        if (sql) {
            // the SQL preview is printed verbatim, without the command log prefix, so the
            // SQL text is never rewritten by the CLI (plan D3/M12)
            String preview = plan.toSqlText(MigrationSqlPreview.MODE_DRY_RUN);
            out.print(preview);
            if (!preview.endsWith("\n")) {
                out.println();
            }
        }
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
                // result-type failure (M6): the same failure document as a thrown failure
                printJsonFailure(querySpace, result);
                return;
            }
            out.println(result.toJson(querySpace, "migrate", MigrationJson.MODE_APPLY,
                    exitCode, jsonZone));
            return;
        }
        super.printResult(querySpace, result, exitCode);
    }
}
