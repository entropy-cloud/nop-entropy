package io.nop.db.migration.diff;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.diff.DiffType;
import io.nop.commons.diff.IDiffValue;
import io.nop.commons.util.StringHelper;
import io.nop.db.migration.api.ISchemaDiffProvider;
import io.nop.db.migration.api.SchemaDiffAspects;
import io.nop.db.migration.api.SchemaDiffOptions;
import io.nop.db.migration.api.SchemaDiffResult;
import io.nop.db.migration.executor.AddColumnExecutor;
import io.nop.db.migration.executor.AlterColumnExecutor;
import io.nop.db.migration.executor.CreateIndexExecutor;
import io.nop.db.migration.executor.CreateTableExecutor;
import io.nop.db.migration.executor.DropColumnExecutor;
import io.nop.db.migration.executor.DropIndexExecutor;
import io.nop.db.migration.executor.DropTableExecutor;
import io.nop.db.migration.executor.RenameColumnExecutor;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropIndexChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.db.migration.model.UniqueConstraint;
import io.nop.dbtool.core.diff.ColumnPairingResult;
import io.nop.dbtool.core.diff.ColumnRenamePairing;
import io.nop.dbtool.core.diff.OrmModelDiffer;
import io.nop.dbtool.core.diff.RenamePair;
import io.nop.orm.model.IColumnModel;
import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.OrmEntityModel;
import io.nop.orm.model.OrmIndexColumnModel;
import io.nop.orm.model.OrmIndexModel;
import io.nop.orm.model.OrmModel;
import io.nop.orm.model.OrmUniqueKeyModel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_KIND;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_NEW_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_OLD_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SCHEMA_DIFF_TABLE_RENAME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SCHEMA_DIFF_UNSUPPORTED_CHANGE;

/**
 * Default {@link ISchemaDiffProvider} implementation: projects the structured
 * (non-rendered) model diff produced by nop-dbtool's {@link OrmModelDiffer}
 * ({@code IDiffValue} tree) into semantic {@link DbChangeModel} migration changes.
 * It is a semantic projection of an existing structured intermediate layer, not a
 * second diff engine; it never consumes rendered {@code DiffDdl} SQL (plan 2681
 * D1(b)/(c)).
 *
 * <p>Automatic output kinds (plan 2681 D3): createTable (with columns and one inline
 * unique constraint), dropTable, renameColumn (deterministic {@link ColumnRenamePairing}
 * evidence), addColumn, dropColumn, alterColumn, createIndex, dropIndex. Table renames
 * are never judged automatically: same-structure different-name evidence fails typed
 * with {@code UNSUPPORTED_TABLE_RENAME} and never produces drop+create (D9). Unique-key
 * changes on surviving tables and other migration-model-inexpressible differences go
 * through {@link SchemaDiffOptions.UnsupportedPolicy}. No code path can produce
 * {@code sql} / {@code customChange} escape-hatch changes.</p>
 *
 * <p>Failure semantics: unloadable input, mismatching querySpaces, unknown aspect
 * names and undecidable situations fail typed — the provider never returns an
 * empty result pretending "no difference" (no silent skipping).</p>
 */
public class DefaultSchemaDiffProvider implements ISchemaDiffProvider {

    @Override
    public SchemaDiffResult diff(OrmModel oldModel, OrmModel newModel, SchemaDiffOptions options) {
        if (oldModel == null || newModel == null) {
            throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                .param(ARG_DETAIL, "old and new ORM models must both be non-null");
        }
        if (options == null) {
            options = SchemaDiffOptions.defaultOptions();
        }
        validateAspects(options);
        validateQuerySpaces(oldModel, newModel);

        // structured model-level diff, no rendering (F4 base layer)
        IDiffValue modelDiff = new OrmModelDiffer().diffTables(oldModel, newModel);
        IDiffValue entitiesDiff = modelDiff == null ? null : modelDiff.getPropDiffs().get("entities");

        List<DbChangeModel> changes = new ArrayList<>();
        List<String> diagnostics = new ArrayList<>();
        List<SchemaDiffResult.UnsupportedChange> unsupported = new ArrayList<>();

        if (entitiesDiff != null && !entitiesDiff.isSame()) {
            collectEntityDiffs(entitiesDiff, oldModel, newModel, options, changes, diagnostics, unsupported);
        }

        if (options.getUnsupportedPolicy() == SchemaDiffOptions.UnsupportedPolicy.FAIL
            && !unsupported.isEmpty()) {
            SchemaDiffResult.UnsupportedChange first = unsupported.get(0);
            throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_UNSUPPORTED_CHANGE)
                .param(ARG_CHANGE_KIND, first.getChangeKind())
                .param(ARG_DETAIL, first.getMessage() + " (and " + (unsupported.size() - 1)
                    + " further unsupported difference(s); policy=fail)");
        }

        return new SchemaDiffResult(changes, diagnostics, unsupported);
    }

    private void validateAspects(SchemaDiffOptions options) {
        for (String aspect : options.getAspects()) {
            if (!SchemaDiffAspects.KNOWN_ASPECTS.contains(aspect)) {
                throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                    .param(ARG_DETAIL, "unknown diff aspect [" + aspect
                        + "]; known aspects: " + SchemaDiffAspects.KNOWN_ASPECTS);
            }
        }
    }

    private void validateQuerySpaces(OrmModel oldModel, OrmModel newModel) {
        Set<String> oldSpaces = collectQuerySpaces(oldModel);
        Set<String> newSpaces = collectQuerySpaces(newModel);
        if (!oldSpaces.equals(newSpaces)) {
            throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID)
                .param(ARG_DETAIL, "the old and new models declare different querySpaces: "
                    + oldSpaces + " vs " + newSpaces);
        }
    }

    private Set<String> collectQuerySpaces(OrmModel model) {
        Set<String> spaces = new LinkedHashSet<>();
        for (IEntityModel entity : model.getEntities()) {
            String querySpace = entity.getQuerySpace();
            spaces.add(querySpace == null ? "" : querySpace);
        }
        return spaces;
    }

    private void collectEntityDiffs(IDiffValue entitiesDiff, OrmModel oldModel, OrmModel newModel,
                                    SchemaDiffOptions options, List<DbChangeModel> changes,
                                    List<String> diagnostics,
                                    List<SchemaDiffResult.UnsupportedChange> unsupported) {
        boolean tablesAspect = aspectEnabled(options, SchemaDiffAspects.TABLES);

        Map<String, IEntityModel> added = new LinkedHashMap<>();
        Map<String, IEntityModel> removed = new LinkedHashMap<>();
        Map<String, IDiffValue> updated = new TreeMap<>();

        if (entitiesDiff.getDiffType() == DiffType.replace) {
            // one side was empty/null: everything on the other side is add or remove
            collectAll(entitiesDiff.getOldValue(), removed);
            collectAll(entitiesDiff.getNewValue(), added);
        } else {
            entitiesDiff.getKeyedElementDiffs().forEach((entityName, entityDiff) -> {
                switch (entityDiff.getDiffType()) {
                    case add:
                        added.put(entityName, (IEntityModel) entityDiff.getNewValue());
                        break;
                    case remove:
                        removed.put(entityName, (IEntityModel) entityDiff.getOldValue());
                        break;
                    case update:
                        updated.put(entityName, entityDiff);
                        break;
                    default:
                        // same / replace handled above; nothing else is expected here
                        break;
                }
            });
        }

        // D9: table rename evidence (same column structure, different name) fails typed
        // before any drop+create is produced.
        if (tablesAspect) {
            detectTableRenames(removed, added);
        }

        if (tablesAspect) {
            for (Map.Entry<String, IEntityModel> entry : added.entrySet()) {
                changes.add(buildCreateTable(entry.getKey(), entry.getValue(), options, diagnostics, unsupported));
            }
            for (Map.Entry<String, IEntityModel> entry : removed.entrySet()) {
                DropTableChange change = new DropTableChange();
                change.setId("diff-drop-table-" + entry.getKey());
                change.setName(entry.getKey());
                change.setType(DropTableExecutor.CHANGE_TYPE);
                changes.add(change);
            }
        }

        for (Map.Entry<String, IDiffValue> entry : updated.entrySet()) {
            IDiffValue entityDiff = entry.getValue();
            IEntityModel oldEntity = (IEntityModel) entityDiff.getOldValue();
            IEntityModel newEntity = (IEntityModel) entityDiff.getNewValue();
            projectEntityUpdate(entry.getKey(), oldEntity, newEntity, options, changes, diagnostics, unsupported);
        }
    }

    private void collectAll(Object entitiesValue, Map<String, IEntityModel> target) {
        if (entitiesValue instanceof Iterable) {
            for (Object obj : (Iterable<?>) entitiesValue) {
                IEntityModel entity = (IEntityModel) obj;
                target.put(entity.getTableName(), entity);
            }
        }
    }

    private void detectTableRenames(Map<String, IEntityModel> removed, Map<String, IEntityModel> added) {
        for (Map.Entry<String, IEntityModel> removedEntry : removed.entrySet()) {
            for (Map.Entry<String, IEntityModel> addedEntry : added.entrySet()) {
                if (sameColumnStructure(removedEntry.getValue(), addedEntry.getValue())) {
                    throw new NopException(ERR_DB_MIGRATION_SCHEMA_DIFF_TABLE_RENAME)
                        .param(ARG_OLD_TABLE_NAME, removedEntry.getKey())
                        .param(ARG_NEW_TABLE_NAME, addedEntry.getKey());
                }
            }
        }
    }

    private boolean sameColumnStructure(IEntityModel oldEntity, IEntityModel newEntity) {
        List<? extends IColumnModel> oldColumns = oldEntity.getColumns();
        List<? extends IColumnModel> newColumns = newEntity.getColumns();
        if (oldColumns.size() != newColumns.size()) {
            return false;
        }
        Map<String, IColumnModel> newByCode = new TreeMap<>();
        for (IColumnModel col : newColumns) {
            newByCode.put(col.getCode(), col);
        }
        for (IColumnModel oldCol : oldColumns) {
            IColumnModel newCol = newByCode.get(oldCol.getCode());
            if (newCol == null) {
                return false;
            }
            if (oldCol.getStdSqlType() != newCol.getStdSqlType()
                || !Objects.equals(oldCol.getPrecision(), newCol.getPrecision())
                || !Objects.equals(oldCol.getScale(), newCol.getScale())
                || oldCol.isMandatory() != newCol.isMandatory()
                || !StringHelper.equals(oldCol.getDefaultValue(), newCol.getDefaultValue())) {
                return false;
            }
        }
        return true;
    }

    private void projectEntityUpdate(String tableName, IEntityModel oldEntity, IEntityModel newEntity,
                                     SchemaDiffOptions options, List<DbChangeModel> changes,
                                     List<String> diagnostics,
                                     List<SchemaDiffResult.UnsupportedChange> unsupported) {
        if (aspectEnabled(options, SchemaDiffAspects.COLUMNS)) {
            projectColumns(tableName, oldEntity, newEntity, options, changes, diagnostics);
        }
        if (aspectEnabled(options, SchemaDiffAspects.INDEXES)) {
            projectIndexes(tableName, oldEntity, newEntity, changes);
        }
        if (aspectEnabled(options, SchemaDiffAspects.UNIQUE_KEYS)) {
            projectUniqueKeys(tableName, oldEntity, newEntity, unsupported);
        }
    }

    private void projectColumns(String tableName, IEntityModel oldEntity, IEntityModel newEntity,
                                SchemaDiffOptions options, List<DbChangeModel> changes,
                                List<String> diagnostics) {
        List<IColumnModel> oldColumns = new ArrayList<>();
        for (IColumnModel col : oldEntity.getColumns()) {
            oldColumns.add(col);
        }
        List<IColumnModel> newColumns = new ArrayList<>();
        for (IColumnModel col : newEntity.getColumns()) {
            newColumns.add(col);
        }
        ColumnPairingResult pairing = ColumnRenamePairing.pair(oldColumns, newColumns);

        // rename-evidence flags are passed through as diagnostics, never dropped silently
        if (pairing.isPropIdSetChanged()) {
            diagnostics.add(tableName + ": " + ColumnRenamePairing.FLAG_PROP_ID_SET_CHANGED
                + " - propId sets differ (suspected renumbering); pairing disabled, all candidates "
                + "fell back to add/drop");
        }
        if (pairing.isSuspiciousMassRename()) {
            diagnostics.add(tableName + ": " + ColumnRenamePairing.FLAG_SUSPICIOUS_MASS_RENAME
                + " - mass rename candidates, human review required");
        }
        diagnostics.addAll(pairing.getDiagnostics());

        for (RenamePair pair : pairing.getRenames()) {
            RenameColumnChange change = new RenameColumnChange();
            change.setId("diff-rename-column-" + tableName + "-"
                + pair.getOldColumn().getCode() + "-to-" + pair.getNewColumn().getCode());
            change.setTableName(tableName);
            change.setColumnName(pair.getOldColumn().getCode());
            change.setNewColumnName(pair.getNewColumn().getCode());
            change.setType(RenameColumnExecutor.CHANGE_TYPE);
            changes.add(change);
        }

        for (IColumnModel col : pairing.getAdded()) {
            AddColumnChange change = new AddColumnChange();
            change.setId("diff-add-column-" + tableName + "-" + col.getCode());
            change.setTableName(tableName);
            change.setType(AddColumnExecutor.CHANGE_TYPE);
            change.setColumns(List.of(buildColumnDefinition(col)));
            changes.add(change);
        }

        for (IColumnModel col : pairing.getDropped()) {
            DropColumnChange change = new DropColumnChange();
            change.setId("diff-drop-column-" + tableName + "-" + col.getCode());
            change.setTableName(tableName);
            change.setColumnName(col.getCode());
            change.setType(DropColumnExecutor.CHANGE_TYPE);
            changes.add(change);
        }

        if (aspectEnabled(options, SchemaDiffAspects.COLUMN_TYPES)
            || aspectEnabled(options, SchemaDiffAspects.NULLABILITY)
            || aspectEnabled(options, SchemaDiffAspects.DEFAULTS)) {
            for (IColumnModel oldCol : pairing.getAltered()) {
                IColumnModel newCol = findByCode(newColumns, oldCol.getCode());
                AlterColumnChange change = buildAlterColumn(tableName, oldCol, newCol, options);
                if (change != null) {
                    changes.add(change);
                }
            }
        }
    }

    /**
     * Builds an alterColumn change carrying only the differences visible under the
     * active aspects; returns {@code null} when every observed difference is
     * filtered out by the aspect filter.
     */
    private AlterColumnChange buildAlterColumn(String tableName, IColumnModel oldCol, IColumnModel newCol,
                                               SchemaDiffOptions options) {
        if (newCol == null) {
            return null;
        }
        AlterColumnChange change = new AlterColumnChange();
        change.setId("diff-alter-column-" + tableName + "-" + oldCol.getCode());
        change.setTableName(tableName);
        change.setColumnName(oldCol.getCode());
        change.setType(AlterColumnExecutor.CHANGE_TYPE);

        boolean any = false;
        if (aspectEnabled(options, SchemaDiffAspects.COLUMN_TYPES)) {
            if (oldCol.getStdSqlType() != newCol.getStdSqlType()) {
                change.setNewType(newCol.getStdSqlType());
                any = true;
            }
            if (!Objects.equals(oldCol.getPrecision(), newCol.getPrecision())) {
                change.setNewSize(newCol.getPrecision());
                any = true;
            }
            if (!Objects.equals(oldCol.getScale(), newCol.getScale())) {
                change.setNewDecimalDigits(newCol.getScale());
                any = true;
            }
        }
        if (aspectEnabled(options, SchemaDiffAspects.NULLABILITY)
            && oldCol.isMandatory() != newCol.isMandatory()) {
            change.setNewNullable(!newCol.isMandatory());
            any = true;
        }
        if (aspectEnabled(options, SchemaDiffAspects.DEFAULTS)
            && !StringHelper.equals(oldCol.getDefaultValue(), newCol.getDefaultValue())) {
            change.setNewDefaultValue(newCol.getDefaultValue());
            any = true;
        }
        return any ? change : null;
    }

    private void projectIndexes(String tableName, IEntityModel oldEntity, IEntityModel newEntity,
                                List<DbChangeModel> changes) {
        Map<String, OrmIndexModel> oldIndexes = indexByName(oldEntity);
        Map<String, OrmIndexModel> newIndexes = indexByName(newEntity);

        for (Map.Entry<String, OrmIndexModel> entry : oldIndexes.entrySet()) {
            OrmIndexModel newIndex = newIndexes.get(entry.getKey());
            if (newIndex == null) {
                DropIndexChange change = new DropIndexChange();
                change.setId("diff-drop-index-" + tableName + "-" + entry.getKey());
                change.setName(entry.getKey());
                change.setTableName(tableName);
                change.setType(DropIndexExecutor.CHANGE_TYPE);
                changes.add(change);
            } else if (!sameIndexDefinition(entry.getValue(), newIndex)) {
                // an in-place index change has no alter element: drop then re-create
                DropIndexChange drop = new DropIndexChange();
                drop.setId("diff-drop-index-" + tableName + "-" + entry.getKey());
                drop.setName(entry.getKey());
                drop.setTableName(tableName);
                drop.setType(DropIndexExecutor.CHANGE_TYPE);
                changes.add(drop);
                changes.add(buildCreateIndex(tableName, newIndex));
            }
        }

        for (Map.Entry<String, OrmIndexModel> entry : newIndexes.entrySet()) {
            if (!oldIndexes.containsKey(entry.getKey())) {
                changes.add(buildCreateIndex(tableName, entry.getValue()));
            }
        }
    }

    private Map<String, OrmIndexModel> indexByName(IEntityModel entity) {
        Map<String, OrmIndexModel> map = new TreeMap<>();
        if (entity instanceof OrmEntityModel) {
            List<OrmIndexModel> indexes = ((OrmEntityModel) entity).getIndexes();
            if (indexes != null) {
                for (OrmIndexModel index : indexes) {
                    map.put(index.getName(), index);
                }
            }
        }
        return map;
    }

    private boolean sameIndexDefinition(OrmIndexModel oldIndex, OrmIndexModel newIndex) {
        if (!Objects.equals(Boolean.TRUE.equals(oldIndex.getUnique()),
            Boolean.TRUE.equals(newIndex.getUnique()))) {
            return false;
        }
        List<OrmIndexColumnModel> oldCols = oldIndex.getColumns() == null
            ? List.of() : oldIndex.getColumns();
        List<OrmIndexColumnModel> newCols = newIndex.getColumns() == null
            ? List.of() : newIndex.getColumns();
        if (oldCols.size() != newCols.size()) {
            return false;
        }
        for (int i = 0; i < oldCols.size(); i++) {
            if (!Objects.equals(oldCols.get(i).getColumnCode(), newCols.get(i).getColumnCode())
                || !Objects.equals(oldCols.get(i).getDesc(), newCols.get(i).getDesc())) {
                return false;
            }
        }
        return true;
    }

    private CreateIndexChange buildCreateIndex(String tableName, OrmIndexModel index) {
        CreateIndexChange change = new CreateIndexChange();
        change.setId("diff-create-index-" + tableName + "-" + index.getName());
        change.setName(index.getName());
        change.setTableName(tableName);
        change.setUnique(Boolean.TRUE.equals(index.getUnique()));
        Set<String> columnNames = new LinkedHashSet<>();
        if (index.getColumns() != null) {
            for (OrmIndexColumnModel col : index.getColumns()) {
                columnNames.add(col.getColumnCode());
            }
        }
        change.setColumnNames(columnNames);
        change.setType(CreateIndexExecutor.CHANGE_TYPE);
        return change;
    }

    /**
     * Unique keys on a surviving table have no migration-model change element
     * (plan 2681 D3 / WI15 Deferred): they surface as explicit unsupported entries
     * under {@link SchemaDiffOptions.UnsupportedPolicy}, never as silent drops.
     */
    private void projectUniqueKeys(String tableName, IEntityModel oldEntity, IEntityModel newEntity,
                                   List<SchemaDiffResult.UnsupportedChange> unsupported) {
        Map<String, OrmUniqueKeyModel> oldKeys = uniqueKeyByIdentity(oldEntity);
        Map<String, OrmUniqueKeyModel> newKeys = uniqueKeyByIdentity(newEntity);

        List<String> changed = new ArrayList<>();
        for (Map.Entry<String, OrmUniqueKeyModel> entry : oldKeys.entrySet()) {
            OrmUniqueKeyModel newKey = newKeys.get(entry.getKey());
            if (newKey == null) {
                changed.add("dropped unique key [" + entry.getKey() + "]");
            } else if (!sameUniqueKeyColumns(entry.getValue(), newKey)) {
                changed.add("changed unique key [" + entry.getKey() + "]");
            }
        }
        for (String name : newKeys.keySet()) {
            if (!oldKeys.containsKey(name)) {
                changed.add("added unique key [" + name + "]");
            }
        }
        for (String detail : changed) {
            unsupported.add(new SchemaDiffResult.UnsupportedChange("uniqueKey", tableName, null,
                "table [" + tableName + "]: " + detail
                    + " - the migration model has no standalone unique-key change element; "
                    + "author it via a successor plan's change type or manually"));
        }
    }

    private Map<String, OrmUniqueKeyModel> uniqueKeyByIdentity(IEntityModel entity) {
        Map<String, OrmUniqueKeyModel> map = new TreeMap<>();
        if (entity instanceof OrmEntityModel) {
            List<OrmUniqueKeyModel> keys = ((OrmEntityModel) entity).getUniqueKeys();
            if (keys != null) {
                for (OrmUniqueKeyModel key : keys) {
                    String identity = StringHelper.isEmpty(key.getConstraint())
                        ? key.getName() : key.getConstraint();
                    map.put(identity, key);
                }
            }
        }
        return map;
    }

    private boolean sameUniqueKeyColumns(OrmUniqueKeyModel oldKey, OrmUniqueKeyModel newKey) {
        List<String> oldCols = oldKey.getColumns() == null ? List.of() : oldKey.getColumns();
        List<String> newCols = newKey.getColumns() == null ? List.of() : newKey.getColumns();
        return oldCols.equals(newCols);
    }

    private CreateTableChange buildCreateTable(String tableName, IEntityModel entity,
                                               SchemaDiffOptions options, List<String> diagnostics,
                                               List<SchemaDiffResult.UnsupportedChange> unsupported) {
        CreateTableChange change = new CreateTableChange();
        change.setId("diff-create-table-" + tableName);
        change.setName(tableName);
        change.setType(CreateTableExecutor.CHANGE_TYPE);

        List<ColumnDefinition> cols = new ArrayList<>();
        for (IColumnModel col : entity.getColumns()) {
            cols.add(buildColumnDefinition(col));
        }
        change.setColumns(cols);

        if (aspectEnabled(options, SchemaDiffAspects.UNIQUE_KEYS)) {
            List<OrmUniqueKeyModel> keys = entity instanceof OrmEntityModel
                ? safeUniqueKeys((OrmEntityModel) entity) : List.of();
            if (!keys.isEmpty()) {
                // the createTable element carries exactly one inline unique constraint;
                // the rest cannot be expressed and go through the unsupported policy
                OrmUniqueKeyModel first = keys.get(0);
                UniqueConstraint constraint = new UniqueConstraint();
                constraint.setName(StringHelper.isEmpty(first.getConstraint())
                    ? first.getName() : first.getConstraint());
                constraint.setColumnNames(new LinkedHashSet<>(mapPropNamesToCodes(entity, first.getColumns())));
                change.setUniqueConstraint(constraint);
                for (OrmUniqueKeyModel rest : keys.subList(1, keys.size())) {
                    diagnostics.add(tableName + ": unique key [" + rest.getName()
                        + "] not embedded in createTable (only one inline uniqueConstraint is expressible)");
                    unsupported.add(new SchemaDiffResult.UnsupportedChange("uniqueKey", tableName, null,
                        "table [" + tableName + "]: createTable can embed only one inline unique constraint; "
                            + "unique key [" + rest.getName() + "] requires manual authoring"));
                }
            }
        }
        return change;
    }

    private List<OrmUniqueKeyModel> safeUniqueKeys(OrmEntityModel entity) {
        List<OrmUniqueKeyModel> keys = entity.getUniqueKeys();
        return keys == null ? List.of() : keys;
    }

    private List<String> mapPropNamesToCodes(IEntityModel entity, List<String> propNames) {
        if (propNames == null) {
            return List.of();
        }
        Map<String, String> codeByProp = new TreeMap<>();
        for (IColumnModel col : entity.getColumns()) {
            codeByProp.put(col.getName(), col.getCode());
        }
        List<String> codes = new ArrayList<>();
        for (String prop : propNames) {
            String code = codeByProp.get(prop);
            codes.add(code == null ? prop : code);
        }
        return codes;
    }

    private ColumnDefinition buildColumnDefinition(IColumnModel col) {
        ColumnDefinition def = new ColumnDefinition();
        def.setName(col.getCode());
        if (col.getStdSqlType() != null) {
            def.setType(col.getStdSqlType());
        }
        def.setSize(col.getPrecision());
        def.setDecimalDigits(col.getScale());
        def.setNullable(!col.isMandatory());
        def.setPrimaryKey(col.isPrimary());
        def.setDefaultValue(col.getDefaultValue());
        return def;
    }

    private IColumnModel findByCode(List<IColumnModel> columns, String code) {
        for (IColumnModel col : columns) {
            if (col.getCode().equals(code)) {
                return col;
            }
        }
        return null;
    }

    private boolean aspectEnabled(SchemaDiffOptions options, String aspect) {
        return options.getAspects().isEmpty() || options.getAspects().contains(aspect);
    }
}
