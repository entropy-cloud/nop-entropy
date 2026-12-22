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
 * {@code db-migration rollback --version V}: rolls back exactly the latest applied
 * version (plan D4). Multi-version selection ({@code --to} / {@code --count} /
 * {@code --last} / {@code --dry-run}) belongs to a later work item.
 */
@CommandLine.Command(name = "rollback", mixinStandardHelpOptions = true,
        description = "Roll back the latest applied migration version")
public class CliDbMigrationRollbackCommand extends AbstractDbMigrationCommand implements Callable<Integer> {

    @CommandLine.Option(names = "--version", required = true, paramLabel = "V",
            description = "Version to roll back; it must be the latest applied version")
    protected String version;

    @Override
    public Integer call() {
        return run(() -> {
            if (!prepare()) {
                return DbMigrationExitCodes.FAILURE;
            }
            return runForQuerySpaces(querySpace -> {
                MigrationResult result = engine().rollback(version, newContext(querySpace));
                printResult(querySpace, result);
                return result != null && result.isSuccess()
                        ? DbMigrationExitCodes.SUCCESS : DbMigrationExitCodes.FAILURE;
            });
        });
    }
}
