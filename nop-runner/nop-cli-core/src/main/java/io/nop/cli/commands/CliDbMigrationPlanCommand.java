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
import io.nop.db.migration.core.MigrationSqlPreview;
import picocli.CommandLine;

import java.util.concurrent.Callable;

/**
 * {@code db-migration plan}: the read-only plan preview (design 01 §5.2, plan D1).
 *
 * <p>It writes nothing, creates no ledger table and takes no whole-command lock. Every
 * version key gets its derived {@code info} state and exactly one action of the seven plan
 * views (plus the explicit {@code NONE}), and the summary line counts them. The exit code is
 * the one of {@code validate}: {@code 0} without an ERROR (warnings included), {@code 3} only
 * when the ERRORs are {@code DIRTY_MIGRATION}, {@code 1} for every other ERROR and {@code 2}
 * for a usage error.</p>
 *
 * <p>{@code --sql} is an orthogonal switch: it asks the same structural model to include
 * the ordered statements of the executable migrations (plan D3/M12). It is never a second
 * interpretation: the preview text is produced from the plan result, and a typed render
 * failure makes the command exit non-zero. {@code --json} is wired by a later phase; an
 * unknown option stays a usage error, never a silent no-op.</p>
 */
@CommandLine.Command(name = "plan", mixinStandardHelpOptions = true,
        description = "Show the read-only migration plan without writing anything")
public class CliDbMigrationPlanCommand extends AbstractDbMigrationCommand implements Callable<Integer> {

    @CommandLine.Option(names = "--sql",
            description = "Include the rendered statements of the executable migrations")
    protected boolean sql;

    @CommandLine.Option(names = "--json",
            description = "Print one JSON document line per querySpace (plan D6)")
    protected boolean json;

    @Override
    public Integer call() {
        return run(() -> {
            if (json) {
                startJson(MigrationJson.MODE_PLAN, MigrationJson.MODE_PLAN);
            }
            if (!prepare()) {
                return DbMigrationExitCodes.FAILURE;
            }
            return runForQuerySpaces(querySpace -> {
                MigrationContext context = newContext(querySpace);
                context.setSqlPreview(sql);
                MigrationPlanResult result = engine().plan(context);
                int exitCode = CliDbMigrationValidateCommand.exitCodeOf(result.getValidation());
                if (result.hasPreviewProblems()) {
                    // a render failure is a command failure even on an otherwise clean ledger
                    exitCode = DbMigrationExitCodes.merge(exitCode, DbMigrationExitCodes.FAILURE);
                }
                printPlan(querySpace, result, exitCode);
                return exitCode;
            });
        });
    }

    private void printPlan(String querySpace, MigrationPlanResult result, int exitCode) {
        if (json) {
            // one JSON document per querySpace: it is the toJsonMap of the same result
            // model the text form is derived from, never a CLI-side second format
            out.println(result.toJson(MigrationJson.MODE_PLAN, MigrationJson.MODE_PLAN,
                    exitCode, jsonZone));
            return;
        }
        out.println("[db-migration] querySpace=" + querySpace + " plan");
        for (String line : result.toText().split("\n")) {
            out.println("[db-migration] " + line);
        }
        if (result.getValidation() != null && !result.getValidation().isClean()) {
            for (String line : result.getValidation().toText().split("\n")) {
                out.println("[db-migration] " + line);
            }
        }
        if (sql) {
            // the SQL preview is a fixed format (M12): it is printed verbatim, without the
            // command log prefix, so the SQL text is never rewritten by the CLI
            String preview = result.toSqlText(MigrationSqlPreview.MODE_PLAN);
            out.print(preview);
            if (!preview.endsWith("\n")) {
                out.println();
            }
        }
    }
}
