/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.executor;

import io.nop.core.lang.eval.IEvalAction;
import io.nop.core.lang.eval.IEvalScope;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.model.ScriptChange;
import io.nop.db.migration.sdk.MigrationSdk;
import io.nop.xlang.api.XLang;

/**
 * The single XPL invocation of a {@code <script>} change (WI23 Phase 2, D3/D7).
 *
 * <p>It reuses the platform {@link IEvalAction} resolution surface (the body is
 * compiled by the migration parser at load time, fail-early) and joins the
 * transaction of the running change: the runner
 * opens no transaction and executes through the same scope the engine's unit
 * transaction provides. It is invoked from the statement execution seam only —
 * there is no second script invocation copy.</p>
 *
 * <p>Injected scope variables (D3): {@code isDryRun} (boolean, D8 semantics:
 * {@code true} only under {@code migrateDryRun} with {@code dryRun="execute"}),
 * {@code querySpace}, {@code version}, {@code changeId}, plus the
 * {@code customChange} runner convention variables {@code sdk}, {@code context},
 * {@code dialect} and {@code change}.</p>
 */
public final class ScriptChangeRunner {
    private ScriptChangeRunner() {
    }

    public static void run(ScriptChange script, MigrationContext context, IDialect dialect,
                           String version, boolean dryRun) {
        IEvalAction body = script.getBody();
        if (body == null) {
            // unreachable through the handler (body is required at render time);
            // kept so a direct runner call can not run a silent no-op
            throw new IllegalStateException(
                    "the script change " + script.getId() + " has no body");
        }

        IEvalScope scope = XLang.newEvalScope();
        scope.setLocalValue("sdk", new MigrationSdk(context));
        scope.setLocalValue("context", context);
        scope.setLocalValue("dialect", dialect);
        scope.setLocalValue("change", script);
        scope.setLocalValue("isDryRun", dryRun);
        scope.setLocalValue("querySpace", context.getQuerySpace());
        scope.setLocalValue("version", version);
        scope.setLocalValue("changeId", script.getId());

        body.invoke(scope);
    }
}
