/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationResult;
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
 * {@code --fake} is a usage error. {@code --dry-run} / {@code --target} belong to a later
 * work item and are not registered.</p>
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
        return run(() -> {
            if (!prepare()) {
                return DbMigrationExitCodes.FAILURE;
            }
            if (outOfOrder != null) {
                entryConfig().setOutOfOrder(outOfOrder);
            }
            return runForQuerySpaces(querySpace -> {
                MigrationContext context = newContext(querySpace);
                context.setAllowExisting(allowExisting);
                if (fake) {
                    context.setFake(true);
                    context.setFakeVersion(version);
                }
                MigrationResult result = engine().migrate(context);
                printResult(querySpace, result);
                return result != null && result.isSuccess()
                        ? DbMigrationExitCodes.SUCCESS : DbMigrationExitCodes.FAILURE;
            });
        });
    }
}
