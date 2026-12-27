/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.ScriptChange;

import java.util.List;

/**
 * Native {@code <script>} handler (WI23): the change carries an xpl
 * {@code <body>} (compiled at load time, fail-early) and an optional
 * {@code <compensate>} reverse body. The statement travels the
 * {@link EscapeHatchStatement} channel with source {@code SCRIPT} and the
 * dry-run strategy note; the plan reports the compiled body's source location
 * (Phase 3, decision C), never a not-previewable marker.
 */
public class ScriptChangeHandler implements IMigrationChangeHandler {

    public static final String LANG_XPL = "xpl";

    @Override
    public String getChangeType() {
        return ChangeTypes.SCRIPT;
    }

    @Override
    public Class<ScriptChange> getChangeModelClass() {
        return ScriptChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    /**
     * WI23 Phase 2 (D4): the script change is declared-reversible. The inverse of a
     * script with {@code <compensate>} is the generated {@code inv:<id>} script whose
     * body is the compensate action; a script without compensate has no inverse (the
     * generator raises the typed not-generatable rejection that the rollback judgment
     * surfaces as "script has no compensate" evidence).
     */
    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::script;
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        ScriptChange script = (ScriptChange) change;
        if (script.getBody() == null) {
            throw RenderSupport.fieldRequired(context, change, "body");
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        // WI23 D5 (Phase 3): the script change is plan-reportable — the escape
        // hatch statement carries the body text as payload, so the plan JSON
        // reports id / kind / dry-run strategy / body instead of a
        // not-previewable marker (which stays for customChange).
        return RenderOutcome.of(List.of(EscapeHatchStatement.script(change, context.getVersion())));
    }
}
