/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import io.nop.db.migration.core.MigrationRepairRequest;
import io.nop.db.migration.core.MigrationRepairResult;
import io.nop.db.migration.core.RepairOption;
import picocli.CommandLine;

import java.util.concurrent.Callable;

/**
 * {@code db-migration repair}: executes exactly one explicit repair action for one
 * explicit version (plan D4). The action group is exclusive and mandatory, so a missing or
 * doubled action is a picocli usage error (exit code 2), not a guessed default.
 */
@CommandLine.Command(name = "repair", mixinStandardHelpOptions = true,
        description = "Repair one migration version with exactly one explicit action")
public class CliDbMigrationRepairCommand extends AbstractDbMigrationCommand implements Callable<Integer> {

    @CommandLine.Option(names = "--version", required = true, paramLabel = "V",
            description = "Version to repair")
    protected String version;

    @CommandLine.ArgGroup(exclusive = true, multiplicity = "1")
    protected RepairAction action;

    @CommandLine.Option(names = "--confirm",
            description = "Confirm an action that changes the meaning of the ledger")
    protected boolean confirm;

    @CommandLine.Option(names = "--allow-destructive",
            description = "Allow an action that loses data")
    protected boolean allowDestructive;

    public static class RepairAction {
        @CommandLine.Option(names = "--resume", description = "Resume the failed attempt")
        protected boolean resume;

        @CommandLine.Option(names = "--compensate", description = "Compensate the successful prefix")
        protected boolean compensate;

        @CommandLine.Option(names = "--mark-applied",
                description = "Mark the attempt as applied (writes SUCCEEDED+fake; cancel with "
                        + "rollback --fake --version V --confirm)")
        protected boolean markApplied;

        @CommandLine.Option(names = "--align-checksum", description = "Align the stored checksum")
        protected boolean alignChecksum;

        @CommandLine.Option(names = "--remove-failed", description = "Remove the failed attempt")
        protected boolean removeFailed;
    }

    @Override
    public Integer call() {
        return run(() -> {
            if (!prepare()) {
                return DbMigrationExitCodes.FAILURE;
            }
            return runForQuerySpaces(querySpace -> {
                MigrationRepairRequest request = MigrationRepairRequest.of(actionKind(), version);
                if (confirm) {
                    request = request.withConfirmation();
                }
                if (allowDestructive) {
                    request = request.withAllowDestructive();
                }
                MigrationRepairResult result = engine().repair(request, newContext(querySpace));
                printRepairResult(querySpace, result);
                return DbMigrationExitCodes.SUCCESS;
            });
        });
    }

    private RepairOption.Kind actionKind() {
        if (action.resume) {
            return RepairOption.Kind.RESUME;
        }
        if (action.compensate) {
            return RepairOption.Kind.COMPENSATE;
        }
        if (action.markApplied) {
            return RepairOption.Kind.MARK_APPLIED;
        }
        if (action.alignChecksum) {
            return RepairOption.Kind.ALIGN_CHECKSUM;
        }
        if (action.removeFailed) {
            return RepairOption.Kind.REMOVE_FAILED;
        }
        throw new IllegalStateException("the exclusive repair action group must select exactly one action");
    }

    private void printRepairResult(String querySpace, MigrationRepairResult result) {
        out.println("[db-migration] querySpace=" + querySpace + " repair");
        if (result == null) {
            out.println("[db-migration] no result returned");
            return;
        }
        out.println("[db-migration]   action=" + result.getAction()
                + " version=" + result.getVersion()
                + " from=" + result.getSourceState()
                + " to=" + result.getTerminalState()
                + " attempt=" + result.getAttempt()
                + " destructive=" + result.isDestructive()
                + " fake=" + result.isFake()
                + " changes=" + result.getChangeIds().size());
    }
}
