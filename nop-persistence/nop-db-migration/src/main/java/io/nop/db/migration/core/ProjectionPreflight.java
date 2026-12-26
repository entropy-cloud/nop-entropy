/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy/nop-entropy
 * Gitee:  https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DeleteDataChange;
import io.nop.db.migration.model.EqlChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.model.UpdateDataChange;
import io.nop.orm.IOrmTemplate;
import io.nop.orm.eql.ast.EqlASTVisitor;
import io.nop.orm.eql.ast.SqlProgram;
import io.nop.orm.eql.ast.SqlTableName;
import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.IOrmModel;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_ENTITY_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PROJECTION_ENTITY_NOT_CREATED;

/**
 * The plan-time (a) time-point judgment of the minimal logical schema projection
 * (WI18 Phase 4 / D5, the WI12 {@code EqlCheckChecker#preflight} precedent).
 *
 * <p>Every change with a projection need (see
 * {@link MigrationEquivalenceClassifier#needsProjection}) references entities through
 * EQL. Those references must hold at the change's position in the run:</p>
 * <ul>
 *   <li>(b) the entity / property names resolve against the command's ORM model - this
 *       is enforced by the platform EQL compiler at the shared render seam
 *       ({@code ERR_DB_MIGRATION_INVALID_EQL}); the preflight leaves that rejection
 *       where it is,</li>
 *   <li>(a) the referenced entity's table exists <em>at this change point</em>: it was
 *       created by an earlier change of the same migration / run (the
 *       {@code entitiesCreated} set, the {@code tablesCreated} pattern of plan D12) or
 *       it is already applied to the querySpace. Anything else fails typed with
 *       {@code ERR_DB_MIGRATION_PROJECTION_ENTITY_NOT_CREATED} - a migration containing
 *       EQL is never applied before the structural change of its dependent object.</li>
 * </ul>
 *
 * <p>Without an ORM runtime the preflight does nothing: the three EQL paths are already
 * rejected at the render seam with {@code ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE}
 * (D4) and the (a) judgment needs the ORM model. There is no best-effort fallback: the
 * (a) judgment either proves the entity exists at the change point or fails typed.</p>
 */
public final class ProjectionPreflight {
    private ProjectionPreflight() {
    }

    /**
     * Runs the (a) time-point judgment over the migration's changeset in order. The
     * {@code entitiesCreated} set carries the tables an earlier migration of this run
     * creates; the tables an earlier change of the same migration creates are accumulated
     * locally (the "create earlier, reference later" window of the same migration).
     */
    public static void preflight(DbMigrationModel migration, MigrationContext context,
                                 Set<String> entitiesCreated) {
        if (migration == null || context == null) {
            return;
        }
        IOrmTemplate ormTemplate = context.getOrmTemplate();
        if (ormTemplate == null) {
            // D4: the no-ORM rejection is owned by the render seam; nothing to add here
            return;
        }
        List<DbChangeModel> changes = migration.getChangeset();
        if (changes == null || changes.isEmpty()) {
            return;
        }
        IOrmModel ormModel = ormTemplate.getOrmModel();
        IJdbcTemplate jdbcTemplate = context.getJdbcTemplate();
        String querySpace = context.getQuerySpace();
        String version = migration.getVersion();
        Set<String> created = entitiesCreated == null ? new LinkedHashSet<>() : new LinkedHashSet<>(entitiesCreated);
        for (DbChangeModel change : changes) {
            if (change != null && MigrationEquivalenceClassifier.needsProjection(change,
                    parseMode(context))) {
                checkChange(change, version, ormModel, jdbcTemplate, querySpace, created);
            }
            collectCreated(change, created);
        }
    }

    /**
     * Run-order schema bookkeeping for the callers that iterate a whole run (plan D12
     * {@code tablesCreated} pattern): every table the migration's changes create.
     */
    public static void collectCreatedTables(DbMigrationModel migration, Set<String> into) {
        if (migration == null || migration.getChangeset() == null) {
            return;
        }
        for (DbChangeModel change : migration.getChangeset()) {
            collectCreated(change, into);
        }
    }

    private static void checkChange(DbChangeModel change, String version, IOrmModel ormModel,
                                    IJdbcTemplate jdbcTemplate, String querySpace,
                                    Set<String> created) {
        for (String entityName : referencedEntities(change, ormModel)) {
            IEntityModel entityModel = ormModel.getEntityModel(entityName);
            if (entityModel == null) {
                // (b) resolvability: the render seam's EQL compiler rejects this with the
                // existing typed error (changeId + EQL text); the preflight adds no second
                // rejection code for the same defect
                continue;
            }
            String table = entityModel.getTableName();
            if (table == null || table.isEmpty() || created.contains(table)) {
                continue;
            }
            if (jdbcTemplate != null && jdbcTemplate.existsTable(querySpace, table)) {
                // created by an earlier migration of an already applied run
                continue;
            }
            throw new NopException(ERR_DB_MIGRATION_PROJECTION_ENTITY_NOT_CREATED)
                    .param(ARG_CHANGE_ID, change.getId())
                    .param(ARG_VERSION, version)
                    .param(ARG_ENTITY_NAME, entityName)
                    .param(ARG_DETAIL, "the entity's table '" + table + "' is neither created by "
                            + "an earlier change of this run nor present in the querySpace at "
                            + "this change point");
        }
    }

    /**
     * The entity names the change references through EQL: the from-clause entity names of
     * the {@code eql} body / EQL view body, and the entity mapped to the change's table
     * for a STRICT {@code <where>} predicate (the same resolution
     * {@code StrictWhereCompiler} performs). Names that do not resolve to an entity are
     * left to the render seam's typed rejection.
     */
    private static Set<String> referencedEntities(DbChangeModel change, IOrmModel ormModel) {
        Set<String> names = new LinkedHashSet<>();
        String type = change.getType();
        if (ChangeTypes.EQL.equals(type)) {
            collectStatementEntities(((EqlChange) change).getBody(), change.getId(), names);
        } else if (ChangeTypes.CREATE_VIEW.equals(type) && change instanceof CreateViewChange) {
            collectStatementEntities(((CreateViewChange) change).getBody(), change.getId(), names);
        } else if (ChangeTypes.UPDATE_DATA.equals(type) || ChangeTypes.DELETE_DATA.equals(type)) {
            String tableName = ChangeTypes.UPDATE_DATA.equals(type)
                    ? ((UpdateDataChange) change).getTableName()
                    : ((DeleteDataChange) change).getTableName();
            if (tableName != null && !tableName.isEmpty()) {
                IEntityModel entityModel = ormModel.getEntityModelByTableName(tableName);
                if (entityModel != null && entityModel.getName() != null) {
                    names.add(entityModel.getName());
                }
            }
        }
        return names;
    }

    private static void collectStatementEntities(String body, String changeId, Set<String> into) {
        if (body == null || body.trim().isEmpty()) {
            return;
        }
        // the same syntax seam as the model validator: a body that does not parse is
        // rejected here with the existing typed error before any entity collection
        SqlProgram program = EqlSupport.parseProgram(body, changeId);
        new EqlASTVisitor() {
            @Override
            public void visitSqlTableName(SqlTableName node) {
                String name = node.getFullName();
                if (name != null && !name.isEmpty()) {
                    into.add(name);
                }
            }
        }.visit(program);
    }

    private static void collectCreated(DbChangeModel change, Set<String> into) {
        if (change == null) {
            return;
        }
        String type = change.getType();
        if (ChangeTypes.CREATE_TABLE.equals(type)) {
            String table = MigrationTableReferences.tableNameOf(change);
            if (table != null && !table.isEmpty()) {
                into.add(table);
            }
        } else if (ChangeTypes.RENAME_TABLE.equals(type) && change instanceof RenameTableChange) {
            String newTable = ((RenameTableChange) change).getNewTableName();
            if (newTable != null && !newTable.isEmpty()) {
                into.add(newTable);
            }
        }
    }

    private static MigrationParseMode parseMode(MigrationContext context) {
        return context.getParseMode() == null ? MigrationParseMode.STRICT : context.getParseMode();
    }
}
