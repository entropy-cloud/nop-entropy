/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import picocli.CommandLine;

import java.util.concurrent.Callable;

/**
 * Parent command of the migration command tree (plan D4).
 *
 * <p>All the operations the engine provides are registered. {@code generate} (plan 2681
 * D6) is the model-to-model generator: it needs no database and no lock. The {@code fake}
 * variants are options of {@code migrate} / {@code rollback}, not subcommands.</p>
 */
@CommandLine.Command(
        name = "db-migration",
        mixinStandardHelpOptions = true,
        description = "Database migration commands: migrate, plan, validate, info, baseline, rollback, repair, upgrade-ledger, generate",
        subcommands = {
                CliDbMigrationMigrateCommand.class,
                CliDbMigrationPlanCommand.class,
                CliDbMigrationValidateCommand.class,
                CliDbMigrationInfoCommand.class,
                CliDbMigrationBaselineCommand.class,
                CliDbMigrationRollbackCommand.class,
                CliDbMigrationRepairCommand.class,
                CliDbMigrationUpgradeLedgerCommand.class,
                CliDbMigrationGenerateCommand.class
        })
public class CliDbMigrationCommand implements Callable<Integer> {

    @CommandLine.Spec
    protected CommandLine.Model.CommandSpec spec;

    @Override
    public Integer call() {
        spec.commandLine().usage(System.err);
        return CommandLine.ExitCode.USAGE;
    }
}
