/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.db.migration.model.DbChangeModel;

import java.util.Collections;
import java.util.List;

/**
 * Result of {@link ISchemaDiffProvider#diff}: semantic changes plus explicit diagnostics.
 *
 * <p>Diagnostics (rename pairing evidence, propId-set-changed, suspicious mass rename,
 * undecidable rename fallbacks) are part of the result, not of a log side channel. An
 * empty change list is only valid when the diff really found no in-scope difference.</p>
 */
public class SchemaDiffResult {
    private final List<DbChangeModel> changes;
    private final List<String> diagnostics;
    private final List<UnsupportedChange> unsupportedChanges;

    public SchemaDiffResult(List<DbChangeModel> changes, List<String> diagnostics,
                            List<UnsupportedChange> unsupportedChanges) {
        this.changes = changes == null ? Collections.emptyList() : List.copyOf(changes);
        this.diagnostics = diagnostics == null ? Collections.emptyList() : List.copyOf(diagnostics);
        this.unsupportedChanges = unsupportedChanges == null ? Collections.emptyList()
                : List.copyOf(unsupportedChanges);
    }

    /**
     * @return the generable semantic changes ({@code DbChangeModel} domain).
     */
    public List<DbChangeModel> getChanges() {
        return changes;
    }

    /**
     * @return diff diagnostics; never {@code null}.
     */
    public List<String> getDiagnostics() {
        return diagnostics;
    }

    /**
     * @return out-of-boundary differences, empty under
     * {@link SchemaDiffOptions.UnsupportedPolicy#FAIL}. Never {@code null}.
     */
    public List<UnsupportedChange> getUnsupportedChanges() {
        return unsupportedChanges;
    }

    /**
     * One model difference that the migration model cannot express.
     */
    public static final class UnsupportedChange {
        private final String changeKind;
        private final String oldName;
        private final String newName;
        private final String message;

        public UnsupportedChange(String changeKind, String oldName, String newName, String message) {
            this.changeKind = changeKind;
            this.oldName = oldName;
            this.newName = newName;
            this.message = message;
        }

        /**
         * @return the difference kind, for example {@code "foreignKey"} or
         * {@code "sequence"}.
         */
        public String getChangeKind() {
            return changeKind;
        }

        /**
         * @return the name on the old side, if any.
         */
        public String getOldName() {
            return oldName;
        }

        /**
         * @return the name on the new side, if any.
         */
        public String getNewName() {
            return newName;
        }

        public String getMessage() {
            return message;
        }
    }
}
