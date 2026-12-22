/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import io.nop.db.migration.ledger.LedgerUpgradeOptions;
import io.nop.db.migration.ledger.LedgerUpgradeResult;
import picocli.CommandLine;

import java.util.concurrent.Callable;

/**
 * {@code db-migration upgrade-ledger}: upgrades a v1 ledger to the v2 ledger (plan D4).
 * It is the only command allowed to write the ledger while a ledger upgrade is
 * incomplete.
 */
@CommandLine.Command(name = "upgrade-ledger", mixinStandardHelpOptions = true,
        description = "Upgrade the v1 migration ledger to the v2 ledger")
public class CliDbMigrationUpgradeLedgerCommand extends AbstractDbMigrationCommand implements Callable<Integer> {

    @CommandLine.Option(names = "--dry-run", description = "Report the upgrade without writing anything")
    protected boolean dryRun;

    @CommandLine.Option(names = "--cleanup", description = "Remove the v1 backup and marker after DONE")
    protected boolean cleanup;

    @Override
    public Integer call() {
        return run(() -> {
            if (!prepare()) {
                return DbMigrationExitCodes.FAILURE;
            }
            return runForQuerySpaces(querySpace -> {
                LedgerUpgradeResult result = engine().upgradeLedger(
                        new LedgerUpgradeOptions(dryRun, cleanup), newContext(querySpace));
                printUpgradeResult(querySpace, result);
                return DbMigrationExitCodes.SUCCESS;
            });
        });
    }

    private void printUpgradeResult(String querySpace, LedgerUpgradeResult result) {
        out.println("[db-migration] querySpace=" + querySpace + " upgrade-ledger");
        if (result == null) {
            out.println("[db-migration] no result returned");
            return;
        }
        out.println("[db-migration]   stage=" + result.getStage()
                + " alreadyV2=" + result.isAlreadyV2()
                + " dryRun=" + result.isDryRun()
                + " cleanedUp=" + result.isCleanedUp()
                + " source=" + result.getSourceRowCount()
                + " mapped=" + result.getMappedRowCount()
                + " inserted=" + result.getInsertedRowCount());
    }
}
