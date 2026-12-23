/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.db.migration.model.ChangeSetAppliedPrecondition;
import io.nop.db.migration.model.ColumnExistsPrecondition;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.CustomConditionPrecondition;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DbPreconditionModel;
import io.nop.db.migration.model.DbTypeFilterChange;
import io.nop.db.migration.model.DbmsPrecondition;
import io.nop.db.migration.model.EqlChange;
import io.nop.db.migration.model.EqlCheckPrecondition;
import io.nop.db.migration.model.ForeignKeyExistsPrecondition;
import io.nop.db.migration.model.IPreconditionContainer;
import io.nop.db.migration.model.IndexExistsPrecondition;
import io.nop.db.migration.model.NotPrecondition;
import io.nop.db.migration.model.RowCountPrecondition;
import io.nop.db.migration.model.SequenceExistsPrecondition;
import io.nop.db.migration.model.TableExistsPrecondition;
import io.nop.db.migration.model.TableIsEmptyPrecondition;
import io.nop.db.migration.model.ViewExistsPrecondition;
import io.nop.db.migration.precondition.PreconditionTypes;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID;

/**
 * Syntax-level validation of EQL-bearing fields and of the precondition tree.
 *
 * <p>This is not the EQL data plane: entity/column resolution against the ORM model,
 * predicate compilation and dialect SQL generation belong to the EQL execution work.
 * It only guarantees that a model never carries EQL that is not exactly one statement of
 * the allowed kind (DML for {@code eql}, a SELECT for view bodies and {@code eqlCheck}).</p>
 *
 * <p>Precondition validation is the model contract, not the evaluator: global id
 * uniqueness, container arity, type-token consistency, mandatory leaf fields and the
 * reserved root id. Every failure is a typed error; there is no "ignore the bad node"
 * branch.</p>
 */
public final class MigrationModelValidator {

    /**
     * Reserved id of the {@code and} node synthesized for a block-level {@code onFail}.
     * It is only legal as the sole top-level precondition.
     */
    public static final String ROOT_PRECONDITION_ID = "__preconditions_root__";

    private MigrationModelValidator() {
    }

    public static void validate(DbMigrationModel model) {
        if (model == null) {
            return;
        }
        validateChangeList(model.getChangeset());
        if (model.getRollback() != null) {
            validateChangeList(model.getRollback().getChanges());
        }
        validatePreconditions(model.getVersion(), model.getPreconditions());
    }

    private static void validateChangeList(List<?> changes) {
        if (changes == null) {
            return;
        }
        for (Object item : changes) {
            if (!(item instanceof DbChangeModel)) {
                continue;
            }
            DbChangeModel change = (DbChangeModel) item;
            if (change instanceof EqlChange) {
                EqlSupport.requireSingleDml(((EqlChange) change).getBody(), change.getId());
            } else if (change instanceof CreateViewChange) {
                CreateViewChange view = (CreateViewChange) change;
                if (view.getBody() != null) {
                    EqlSupport.requireSingleSelect(view.getBody(), change.getId());
                }
            } else if (change instanceof DbTypeFilterChange) {
                validateChangeList(((DbTypeFilterChange) change).getChanges());
            }
        }
    }

    // ------------------------------------------------------------------
    // precondition tree
    // ------------------------------------------------------------------

    private static void validatePreconditions(String version, List<DbPreconditionModel> nodes) {
        if (nodes == null || nodes.isEmpty()) {
            return;
        }
        Set<String> ids = new HashSet<>();
        boolean soleTopLevel = nodes.size() == 1;
        for (int i = 0; i < nodes.size(); i++) {
            validatePrecondition(version, nodes.get(i), ids, soleTopLevel && i == 0);
        }
    }

    private static void validatePrecondition(String version, DbPreconditionModel node,
                                             Set<String> ids, boolean rootPosition) {
        if (node == null) {
            throw invalid(version, null, "precondition node is null");
        }

        String id = node.getId();
        if (StringHelper.isBlank(id)) {
            throw invalid(version, id, "precondition id is required");
        }
        if (!ids.add(id)) {
            throw invalid(version, id, "duplicate precondition id in the same precondition tree");
        }
        if (ROOT_PRECONDITION_ID.equals(id) && !rootPosition) {
            throw invalid(version, id, "reserved precondition id may only be the synthesized root");
        }

        String derivedType;
        try {
            derivedType = PreconditionTypes.typeOf(node);
        } catch (NopException e) {
            if (e.getParam(ARG_VERSION) == null) {
                e.param(ARG_VERSION, version);
            }
            if (e.getParam(ARG_PRECONDITION_ID) == null) {
                e.param(ARG_PRECONDITION_ID, id);
            }
            throw e;
        }

        String declaredType = node.getType();
        if (declaredType != null && !declaredType.equals(derivedType)) {
            throw invalid(version, id, "declared type [" + declaredType
                + "] does not match the model class type [" + derivedType + "]");
        }

        if (node instanceof IPreconditionContainer) {
            validateContainer(version, node, id, rootPosition, ids);
        } else {
            validateLeaf(version, node, id);
        }
    }

    private static void validateContainer(String version, DbPreconditionModel node, String id,
                                          boolean rootPosition, Set<String> ids) {
        List<DbPreconditionModel> children = ((IPreconditionContainer) node).getPreconditions();
        int size = children == null ? 0 : children.size();
        boolean synthesizedRoot = rootPosition && ROOT_PRECONDITION_ID.equals(id);
        String type = PreconditionTypes.typeOf(node);

        if (node instanceof NotPrecondition) {
            if (size != 1) {
                throw invalid(version, id, "not requires exactly one child, got " + size);
            }
        } else {
            if (size == 0) {
                throw invalid(version, id, type + " requires at least one child");
            }
            if (size < 2 && !synthesizedRoot) {
                throw invalid(version, id, type + " requires at least two children, got " + size);
            }
        }

        if (children != null) {
            for (DbPreconditionModel child : children) {
                validatePrecondition(version, child, ids, false);
            }
        }
    }

    private static void validateLeaf(String version, DbPreconditionModel node, String id) {
        if (node instanceof TableExistsPrecondition) {
            requireField(version, id, ((TableExistsPrecondition) node).getTableName(), "tableName");
        } else if (node instanceof ColumnExistsPrecondition) {
            ColumnExistsPrecondition column = (ColumnExistsPrecondition) node;
            requireField(version, id, column.getTableName(), "tableName");
            requireField(version, id, column.getColumnName(), "columnName");
        } else if (node instanceof IndexExistsPrecondition) {
            requireField(version, id, ((IndexExistsPrecondition) node).getIndexName(), "indexName");
        } else if (node instanceof ForeignKeyExistsPrecondition) {
            requireField(version, id, ((ForeignKeyExistsPrecondition) node).getConstraintName(), "constraintName");
        } else if (node instanceof ViewExistsPrecondition) {
            requireField(version, id, ((ViewExistsPrecondition) node).getViewName(), "viewName");
        } else if (node instanceof SequenceExistsPrecondition) {
            requireField(version, id, ((SequenceExistsPrecondition) node).getSequenceName(), "sequenceName");
        } else if (node instanceof TableIsEmptyPrecondition) {
            requireField(version, id, ((TableIsEmptyPrecondition) node).getTableName(), "tableName");
        } else if (node instanceof RowCountPrecondition) {
            RowCountPrecondition rowCount = (RowCountPrecondition) node;
            requireField(version, id, rowCount.getTableName(), "tableName");
            if (rowCount.getMin() == null && rowCount.getMax() == null) {
                throw invalid(version, id, "rowCount requires at least one of min / max");
            }
            if (rowCount.getMin() != null && rowCount.getMax() != null
                && rowCount.getMin() > rowCount.getMax()) {
                throw invalid(version, id, "rowCount min must not be greater than max");
            }
        } else if (node instanceof DbmsPrecondition) {
            Set<String> dbTypes = ((DbmsPrecondition) node).getDbTypes();
            if (dbTypes == null || dbTypes.isEmpty()) {
                throw invalid(version, id, "dbms requires a non-empty dbTypes set");
            }
        } else if (node instanceof ChangeSetAppliedPrecondition) {
            requireField(version, id, ((ChangeSetAppliedPrecondition) node).getVersion(), "version");
        } else if (node instanceof EqlCheckPrecondition) {
            String body = ((EqlCheckPrecondition) node).getBody();
            if (StringHelper.isBlank(body)) {
                throw invalid(version, id, "eqlCheck requires a non-empty EQL body");
            }
            EqlSupport.requireSingleSelect(body, id);
            EqlSupport.requireNoParameters(body, id);
        } else if (node instanceof CustomConditionPrecondition) {
            // the expression is optional in the xdef; an empty expression is a
            // checker-level typed failure (Phase 2), not a model-shape error here
        }
    }

    private static void requireField(String version, String id, String value, String field) {
        if (StringHelper.isBlank(value)) {
            throw invalid(version, id, field + " is required");
        }
    }

    private static NopException invalid(String version, String id, String detail) {
        return new NopException(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID)
            .param(ARG_VERSION, version)
            .param(ARG_PRECONDITION_ID, id)
            .param(ARG_DETAIL, detail);
    }
}
