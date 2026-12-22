/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.model.DbChangeModel;

/**
 * Small handler implementations shared by the phase-1 tests.
 */
final class TestHandlers {
    private TestHandlers() {
    }

    static class WrongModelHandler extends FixedHandler {
        private final Class<? extends AbstractComponentModel> modelClass;

        WrongModelHandler(String changeType, Class<? extends AbstractComponentModel> modelClass) {
            super(changeType, new ChangeDeclarations(GuardKind.NONE, ReplayClass.MANUAL,
                    Atomicity.MULTI_STATEMENT, Reversibility.IMPOSSIBLE, null,
                    BeforeImageRequirement.NONE));
            this.modelClass = modelClass;
        }

        @Override
        public Class<? extends AbstractComponentModel> getChangeModelClass() {
            return modelClass;
        }
    }

    static class FixedHandler implements IMigrationChangeHandler {
        private final String changeType;
        private final ChangeDeclarations declarations;

        FixedHandler(String changeType, ChangeDeclarations declarations) {
            this.changeType = changeType;
            this.declarations = declarations;
        }

        @Override
        public String getChangeType() {
            return changeType;
        }

        @Override
        public Class<? extends AbstractComponentModel> getChangeModelClass() {
            return DbChangeModel.class;
        }

        @Override
        public ChangeDeclarations getDeclarations() {
            return declarations;
        }

        @Override
        public void validate(DbChangeModel change, MigrationRenderContext context) {
        }

        @Override
        public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
            return RenderOutcome.empty("test handler");
        }
    }
}
