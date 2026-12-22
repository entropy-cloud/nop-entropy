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
 * {@code db-migration migrate}: applies every pending migration of every querySpace.
 *
 * <p>{@code --dry-run} / {@code --target} / {@code --fake} belong to later work items and
 * are not registered.</p>
 */
@CommandLine.Command(name = "migrate", mixinStandardHelpOptions = true,
        description = "Apply every pending migration")
public class CliDbMigrationMigrateCommand extends AbstractDbMigrationCommand implements Callable<Integer> {

    @Override
    public Integer call() {
        return run(() -> {
            if (!prepare()) {
                return DbMigrationExitCodes.FAILURE;
            }
            return runForQuerySpaces(querySpace -> {
                MigrationResult result = engine().migrate(newContext(querySpace));
                printResult(querySpace, result);
                return result != null && result.isSuccess()
                        ? DbMigrationExitCodes.SUCCESS : DbMigrationExitCodes.FAILURE;
            });
        });
    }
}
