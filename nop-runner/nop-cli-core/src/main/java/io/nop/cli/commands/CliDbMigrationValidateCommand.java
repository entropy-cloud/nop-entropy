/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import io.nop.db.migration.core.MigrationProblemCode;
import io.nop.db.migration.core.MigrationValidationResult;
import picocli.CommandLine;

import java.util.concurrent.Callable;

/**
 * {@code db-migration validate}: the read-only diagnostic of the migration state (design 04
 * §7.1/§8.2, plan D1/D2).
 *
 * <p>It writes nothing and takes no whole-command lock. The exit code is the one of the
 * result: {@code 0} without an ERROR (warnings included), {@code 3} only when the ERRORs are
 * {@code DIRTY_MIGRATION} (a human repair is required), {@code 1} for every other ERROR and
 * {@code 2} for a usage error. {@code --json} prints the same structured model as JSON.
 * {@code --out-of-order} overrides the configured policy for this command (plan D7/F15).</p>
 */
@CommandLine.Command(name = "validate", mixinStandardHelpOptions = true,
        description = "Validate the migration state without writing anything")
public class CliDbMigrationValidateCommand extends AbstractDbMigrationCommand implements Callable<Integer> {

    @CommandLine.Option(names = "--json", description = "Print the structured result as JSON")
    protected boolean json;

    @CommandLine.Option(names = "--out-of-order", paramLabel = "MODE",
            description = "Out-of-order policy for this command: fail (default), ignore or execute")
    protected String outOfOrder;

    @Override
    public Integer call() {
        return run(() -> {
            if (!prepare()) {
                return DbMigrationExitCodes.FAILURE;
            }
            if (outOfOrder != null) {
                entryConfig().setOutOfOrder(outOfOrder);
            }
            return runForQuerySpaces(querySpace -> {
                MigrationValidationResult result = engine().validate(newContext(querySpace));
                printValidation(querySpace, result);
                return exitCodeOf(result);
            });
        });
    }

    /**
     * The exit code of one validation result: {@code 3} only for a pure
     * {@code DIRTY_MIGRATION} outcome, {@code 1} for any other ERROR and {@code 0} when there
     * is none. A WARN never changes the exit code.
     */
    public static int exitCodeOf(MigrationValidationResult result) {
        if (result == null || !result.hasErrors()) {
            return DbMigrationExitCodes.SUCCESS;
        }
        if (result.hasOnlyErrors(MigrationProblemCode.DIRTY_MIGRATION)) {
            return DbMigrationExitCodes.REPAIR_REQUIRED;
        }
        return DbMigrationExitCodes.FAILURE;
    }

    private void printValidation(String querySpace, MigrationValidationResult result) {
        if (json) {
            // one JSON document per querySpace line: it is the same model as the text form
            out.println(result.toJson());
            return;
        }
        out.println("[db-migration] querySpace=" + querySpace + " validate");
        for (String line : result.toText().split("\n")) {
            out.println("[db-migration] " + line);
        }
    }
}
