/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.CustomChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbTypeFilterChange;
import io.nop.db.migration.model.DeleteDataChange;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropIndexChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.DropViewChange;
import io.nop.db.migration.model.EqlChange;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.LoadDataChange;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.model.SqlFileChange;
import io.nop.db.migration.model.UpdateDataChange;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The per-type static declarations (D6) and model classes of the 21 change
 * types. Values are conservative by construction: no type declares
 * {@code REPLAY_SAFE} without idempotency evidence, and {@code dbTypeFilter}
 * declares the wrapper floor rather than deriving it from nested changes
 * (nested derivation belongs to the guard phase).
 */
public final class DefaultChangeContracts {
    private static final ChangeDeclarations CONSERVATIVE = new ChangeDeclarations(
            GuardKind.NONE, ReplayClass.MANUAL, Atomicity.MULTI_STATEMENT,
            Reversibility.IMPOSSIBLE, null, BeforeImageRequirement.NONE);

    private static final Map<String, ChangeDeclarations> DECLARATIONS;
    private static final Map<String, Class<? extends AbstractComponentModel>> MODEL_CLASSES;

    static {
        Map<String, ChangeDeclarations> declarations = new LinkedHashMap<>();
        declarations.put(ChangeTypes.CREATE_TABLE, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.LOSSY, ChangeTypes.DROP_TABLE,
                BeforeImageRequirement.NONE));
        declarations.put(ChangeTypes.DROP_TABLE, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.IMPOSSIBLE, null,
                BeforeImageRequirement.STRUCTURE_AND_DATA));
        declarations.put(ChangeTypes.RENAME_TABLE, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.EXACT, ChangeTypes.RENAME_TABLE,
                BeforeImageRequirement.NONE));
        declarations.put(ChangeTypes.RENAME_COLUMN, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.EXACT, ChangeTypes.RENAME_COLUMN,
                BeforeImageRequirement.NONE));
        declarations.put(ChangeTypes.ADD_COLUMN, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.LOSSY, ChangeTypes.DROP_COLUMN,
                BeforeImageRequirement.NONE));
        declarations.put(ChangeTypes.DROP_COLUMN, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL, ChangeTypes.ADD_COLUMN,
                BeforeImageRequirement.STRUCTURE_AND_DATA));
        declarations.put(ChangeTypes.ALTER_COLUMN, declaration(GuardKind.NONE,
                ReplayClass.TRANSACTIONAL_ONLY, Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL,
                ChangeTypes.ALTER_COLUMN, BeforeImageRequirement.STRUCTURE));
        declarations.put(ChangeTypes.CREATE_INDEX, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.EXACT, ChangeTypes.DROP_INDEX,
                BeforeImageRequirement.NONE));
        declarations.put(ChangeTypes.DROP_INDEX, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL, ChangeTypes.CREATE_INDEX,
                BeforeImageRequirement.STRUCTURE));
        declarations.put(ChangeTypes.CREATE_VIEW, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.EXACT, ChangeTypes.DROP_VIEW,
                BeforeImageRequirement.NONE));
        declarations.put(ChangeTypes.DROP_VIEW, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL, ChangeTypes.CREATE_VIEW,
                BeforeImageRequirement.STRUCTURE));
        declarations.put(ChangeTypes.SQL, declaration(GuardKind.NONE, ReplayClass.MANUAL,
                Atomicity.MULTI_STATEMENT, Reversibility.IMPOSSIBLE, null,
                BeforeImageRequirement.NONE));
        declarations.put(ChangeTypes.INSERT_DATA, declaration(GuardKind.NONE,
                ReplayClass.NON_REPLAYABLE, Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL,
                ChangeTypes.DELETE_DATA, BeforeImageRequirement.DATA));
        declarations.put(ChangeTypes.UPDATE_DATA, declaration(GuardKind.NONE,
                ReplayClass.NON_REPLAYABLE, Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL,
                ChangeTypes.UPDATE_DATA, BeforeImageRequirement.DATA));
        declarations.put(ChangeTypes.DELETE_DATA, declaration(GuardKind.NONE,
                ReplayClass.NON_REPLAYABLE, Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL,
                ChangeTypes.INSERT_DATA, BeforeImageRequirement.DATA));
        declarations.put(ChangeTypes.CUSTOM_CHANGE, declaration(GuardKind.NONE, ReplayClass.MANUAL,
                Atomicity.MULTI_STATEMENT, Reversibility.IMPOSSIBLE, null,
                BeforeImageRequirement.NONE));
        // WI23 Phase 1 skeleton: script is conservative until the declared-reversible
        // (compensate) class lands in the rollback decision table (Phase 2).
        // WI23 D4: declared-reversible. The script is its own inverse change type: the
        // generator wraps <compensate> into the generated inv:<id> script; a script
        // without compensate yields the typed "no compensate" evidence instead. The
        // compensate correctness itself is the author contract (xdef annotation).
        declarations.put(ChangeTypes.SCRIPT, declaration(GuardKind.NONE, ReplayClass.MANUAL,
                Atomicity.MULTI_STATEMENT, Reversibility.EXACT, ChangeTypes.SCRIPT,
                BeforeImageRequirement.NONE));
        declarations.put(ChangeTypes.EQL, declaration(GuardKind.NONE, ReplayClass.NON_REPLAYABLE,
                Atomicity.SINGLE_STATEMENT, Reversibility.IMPOSSIBLE, null,
                BeforeImageRequirement.NONE));
        declarations.put(ChangeTypes.DB_TYPE_FILTER, declaration(GuardKind.NONE, ReplayClass.MANUAL,
                Atomicity.MULTI_STATEMENT, Reversibility.IMPOSSIBLE, null,
                BeforeImageRequirement.NONE));
        // v3: loadData is declared-reversible with a per-row delete by deleteKey; a
        // loadData without deleteKey yields the typed not-generatable rejection.
        declarations.put(ChangeTypes.LOAD_DATA, declaration(GuardKind.NONE, ReplayClass.NON_REPLAYABLE,
                Atomicity.MULTI_STATEMENT, Reversibility.EXACT, ChangeTypes.LOAD_DATA,
                BeforeImageRequirement.NONE));
        declarations.put(ChangeTypes.SQL_FILE, declaration(GuardKind.NONE, ReplayClass.MANUAL,
                Atomicity.MULTI_STATEMENT, Reversibility.IMPOSSIBLE, null,
                BeforeImageRequirement.NONE));
        DECLARATIONS = Collections.unmodifiableMap(declarations);

        Map<String, Class<? extends AbstractComponentModel>> modelClasses = new LinkedHashMap<>();
        modelClasses.put(ChangeTypes.CREATE_TABLE, CreateTableChange.class);
        modelClasses.put(ChangeTypes.DROP_TABLE, DropTableChange.class);
        modelClasses.put(ChangeTypes.RENAME_TABLE, RenameTableChange.class);
        modelClasses.put(ChangeTypes.RENAME_COLUMN, RenameColumnChange.class);
        modelClasses.put(ChangeTypes.ADD_COLUMN, AddColumnChange.class);
        modelClasses.put(ChangeTypes.DROP_COLUMN, DropColumnChange.class);
        modelClasses.put(ChangeTypes.ALTER_COLUMN, AlterColumnChange.class);
        modelClasses.put(ChangeTypes.CREATE_INDEX, CreateIndexChange.class);
        modelClasses.put(ChangeTypes.DROP_INDEX, DropIndexChange.class);
        modelClasses.put(ChangeTypes.CREATE_VIEW, CreateViewChange.class);
        modelClasses.put(ChangeTypes.DROP_VIEW, DropViewChange.class);
        modelClasses.put(ChangeTypes.SQL, SqlChange.class);
        modelClasses.put(ChangeTypes.INSERT_DATA, InsertDataChange.class);
        modelClasses.put(ChangeTypes.UPDATE_DATA, UpdateDataChange.class);
        modelClasses.put(ChangeTypes.DELETE_DATA, DeleteDataChange.class);
        modelClasses.put(ChangeTypes.CUSTOM_CHANGE, CustomChange.class);
        modelClasses.put(ChangeTypes.SCRIPT, io.nop.db.migration.model.ScriptChange.class);
        modelClasses.put(ChangeTypes.EQL, EqlChange.class);
        modelClasses.put(ChangeTypes.DB_TYPE_FILTER, DbTypeFilterChange.class);
        modelClasses.put(ChangeTypes.LOAD_DATA, LoadDataChange.class);
        modelClasses.put(ChangeTypes.SQL_FILE, SqlFileChange.class);
        MODEL_CLASSES = Collections.unmodifiableMap(modelClasses);
    }

    private DefaultChangeContracts() {
    }

    private static ChangeDeclarations declaration(GuardKind guardKind, ReplayClass replayClass,
                                                  Atomicity atomicity, Reversibility reversibility,
                                                  String inverseChangeType,
                                                  BeforeImageRequirement beforeImageRequirement) {
        return new ChangeDeclarations(guardKind, replayClass, atomicity, reversibility,
                inverseChangeType, beforeImageRequirement);
    }

    /**
     * Declarations of a change type; unknown types (test probes) get the
     * conservative declaration, never an optimistic one.
     */
    public static ChangeDeclarations declarationsFor(String changeType) {
        ChangeDeclarations declarations = DECLARATIONS.get(changeType);
        return declarations == null ? CONSERVATIVE : declarations;
    }

    /**
     * Model class of a change type; test probe types accept any change model.
     */
    public static Class<? extends AbstractComponentModel> modelClassFor(String changeType) {
        Class<? extends AbstractComponentModel> modelClass = MODEL_CLASSES.get(changeType);
        return modelClass == null ? DbChangeModel.class : modelClass;
    }

    public static Map<String, ChangeDeclarations> allDeclarations() {
        return DECLARATIONS;
    }
}
