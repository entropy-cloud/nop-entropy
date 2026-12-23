/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import io.nop.db.migration.core.MigrationInfoResult;
import picocli.CommandLine;

import java.util.concurrent.Callable;

/**
 * {@code db-migration info}: the read-only derivation of the twelve migration display states
 * (design 04 §7.2, plan D4).
 *
 * <p>It writes nothing, creates no ledger table and takes no whole-command lock. The exit
 * code is {@code 0} for a normal run, {@code 1} for a read/consistency failure (an unknown
 * ledger token is a typed failure, never a display state) and {@code 2} for a usage error.
 * {@code --json} prints the same structured model as JSON.</p>
 */
@CommandLine.Command(name = "info", mixinStandardHelpOptions = true,
        description = "Show the derived migration states without writing anything")
public class CliDbMigrationInfoCommand extends AbstractDbMigrationCommand implements Callable<Integer> {

    @CommandLine.Option(names = "--json", description = "Print the derived rows as JSON")
    protected boolean json;

    @Override
    public Integer call() {
        return run(() -> {
            if (!prepare()) {
                return DbMigrationExitCodes.FAILURE;
            }
            return runForQuerySpaces(querySpace -> {
                MigrationInfoResult result = engine().info(newContext(querySpace));
                printInfo(querySpace, result);
                return DbMigrationExitCodes.SUCCESS;
            });
        });
    }

    private void printInfo(String querySpace, MigrationInfoResult result) {
        if (json) {
            // one JSON document per querySpace line: it is the same model as the text table
            out.println(result.toJson());
            return;
        }
        out.println("[db-migration] querySpace=" + querySpace + " info");
        for (String line : result.toText().split("\n")) {
            out.println("[db-migration] " + line);
        }
    }
}
