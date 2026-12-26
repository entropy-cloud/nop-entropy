/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import io.nop.db.migration.core.MigrationResult;
import picocli.CommandLine;

import java.util.concurrent.Callable;

/**
 * {@code db-migration baseline}: takes an existing database over by writing one explicit
 * baseline history row (design 04 §7.3, plan D5).
 *
 * <p>The command is a thin adapter: {@code --version V} is required (there is no implicit
 * default from the configured lower bound) and {@code --confirm} is required to raise the
 * baseline above its current effective value. Any ledger residue rejects the command with
 * exit code 3; the other typed rejections exit with 1 and a usage error with 2.</p>
 */
@CommandLine.Command(name = "baseline", mixinStandardHelpOptions = true,
        description = "Take an existing database over by writing an explicit baseline row")
public class CliDbMigrationBaselineCommand extends AbstractDbMigrationCommand implements Callable<Integer> {

    @CommandLine.Option(names = "--version", required = true, paramLabel = "V",
            description = "Versioned migration key to take over (never a repeatable one)")
    protected String version;

    @CommandLine.Option(names = "--confirm",
            description = "Confirm raising the baseline above its current effective value")
    protected boolean confirm;

    @Override
    public Integer call() {
        return run(() -> {
            if (!prepare()) {
                return DbMigrationExitCodes.FAILURE;
            }
            return runForQuerySpaces(querySpace -> {
                MigrationResult result = engine().baseline(version, confirm, newContext(querySpace));
                boolean success = result != null && result.isSuccess();
                int exitCode = success ? DbMigrationExitCodes.SUCCESS : DbMigrationExitCodes.FAILURE;
                printResult(querySpace, result, exitCode);
                return exitCode;
            });
        });
    }
}
