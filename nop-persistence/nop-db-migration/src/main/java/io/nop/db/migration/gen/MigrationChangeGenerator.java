/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.gen;

import io.nop.commons.type.StdSqlType;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.xml.XNode;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.executor.AddColumnExecutor;
import io.nop.db.migration.executor.AlterColumnExecutor;
import io.nop.db.migration.executor.CreateTableExecutor;
import io.nop.db.migration.executor.DropColumnExecutor;
import io.nop.db.migration.executor.DropTableExecutor;
import io.nop.db.migration.executor.RenameColumnExecutor;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.dbtool.core.diff.ColumnPairingResult;
import io.nop.dbtool.core.diff.ColumnRenamePairing;
import io.nop.dbtool.core.diff.RenamePair;
import io.nop.orm.model.IColumnModel;
import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.OrmModel;
import io.nop.xlang.xdsl.DslModelHelper;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Generates versioned migration change entries from the old and new versions
 * of an ORM model: column add/alter/drop plus deterministic propId-identity
 * renameColumn entries (see {@link ColumnRenamePairing}).
 *
 * <p>The generator only produces entries: it never connects to a database and
 * never executes anything. Generated entries require human review before being
 * executed by the migration tool. Entity-level tables that only exist on one
 * side produce create/drop table entries; index/unique-key/foreign-key and
 * data entries are out of scope and must be authored manually.
 */
public class MigrationChangeGenerator {

    /**
     * Loads an ORM model from an orm.xml file.
     */
    public OrmModel loadOrmModel(File ormFile) {
        return (OrmModel) DslModelHelper.loadDslModel(
            new io.nop.core.resource.impl.FileResource(ormFile));
    }

    public MigrationGenerationResult generate(OrmModel oldModel, OrmModel newModel) {
        MigrationGenerationResult result = new MigrationGenerationResult();
        List<DbChangeModel> changes = result.getChanges();

        Map<String, IEntityModel> oldEntities = indexByTableName(oldModel);
        Map<String, IEntityModel> newEntities = indexByTableName(newModel);

        for (Map.Entry<String, IEntityModel> entry : newEntities.entrySet()) {
            String tableName = entry.getKey();
            IEntityModel newEntity = entry.getValue();
            IEntityModel oldEntity = oldEntities.get(tableName);
            if (oldEntity == null) {
                changes.add(buildCreateTable(tableName, newEntity));
                continue;
            }
            generateTableChanges(tableName, oldEntity, newEntity, result);
        }

        for (Map.Entry<String, IEntityModel> entry : oldEntities.entrySet()) {
            if (!newEntities.containsKey(entry.getKey())) {
                DropTableChange change = new DropTableChange();
                change.setId("gen-drop-table-" + entry.getKey());
                change.setName(entry.getKey());
                change.setType(DropTableExecutor.CHANGE_TYPE);
                result.getChanges().add(change);
            }
        }

        return result;
    }

    private void generateTableChanges(String tableName, IEntityModel oldEntity,
                                      IEntityModel newEntity, MigrationGenerationResult result) {
        List<IColumnModel> oldColumns = new ArrayList<>(oldEntity.getColumns());
        List<IColumnModel> newColumns = new ArrayList<>(newEntity.getColumns());
        ColumnPairingResult pairing = ColumnRenamePairing.pair(oldColumns, newColumns);

        if (pairing.isPropIdSetChanged()) {
            result.getReport().add(tableName + ": " + ColumnRenamePairing.FLAG_PROP_ID_SET_CHANGED
                + " - propId sets differ (suspected renumbering); pairing disabled, all candidates fall back to add/drop");
        }
        if (pairing.isSuspiciousMassRename()) {
            result.getReport().add(tableName + ": " + ColumnRenamePairing.FLAG_SUSPICIOUS_MASS_RENAME
                + " - mass rename candidates, human review required");
        }
        result.getDiagnostics().addAll(pairing.getDiagnostics());

        for (RenamePair pair : pairing.getRenames()) {
            RenameColumnChange change = new RenameColumnChange();
            change.setId("gen-rename-column-" + tableName + "-"
                + pair.getOldColumn().getCode() + "-to-" + pair.getNewColumn().getCode());
            change.setTableName(tableName);
            change.setColumnName(pair.getOldColumn().getCode());
            change.setNewColumnName(pair.getNewColumn().getCode());
            change.setType(RenameColumnExecutor.CHANGE_TYPE);
            result.getChanges().add(change);
        }

        for (IColumnModel col : pairing.getAdded()) {
            AddColumnChange change = new AddColumnChange();
            change.setId("gen-add-column-" + tableName + "-" + col.getCode());
            change.setTableName(tableName);
            change.setType(AddColumnExecutor.CHANGE_TYPE);
            change.setColumns(List.of(buildColumnDefinition(col)));
            result.getChanges().add(change);
        }

        for (IColumnModel col : pairing.getDropped()) {
            DropColumnChange change = new DropColumnChange();
            change.setId("gen-drop-column-" + tableName + "-" + col.getCode());
            change.setTableName(tableName);
            change.setColumnName(col.getCode());
            change.setType(DropColumnExecutor.CHANGE_TYPE);
            result.getChanges().add(change);
        }

        for (IColumnModel col : pairing.getAltered()) {
            IColumnModel newCol = findByName(newColumns, col.getCode());
            AlterColumnChange change = new AlterColumnChange();
            change.setId("gen-alter-column-" + tableName + "-" + col.getCode());
            change.setTableName(tableName);
            change.setColumnName(col.getCode());
            change.setType(AlterColumnExecutor.CHANGE_TYPE);
            if (newCol != null) {
                if (newCol.getStdSqlType() != col.getStdSqlType()) {
                    change.setNewType(newCol.getStdSqlType());
                }
                if (!valueEquals(newCol.getPrecision(), col.getPrecision())) {
                    change.setNewSize(newCol.getPrecision());
                }
                if (!valueEquals(newCol.getScale(), col.getScale())) {
                    change.setNewDecimalDigits(newCol.getScale());
                }
                if (newCol.isMandatory() != col.isMandatory()) {
                    change.setNewNullable(!newCol.isMandatory());
                }
                if (!StringHelper.equals(newCol.getDefaultValue(), col.getDefaultValue())) {
                    change.setNewDefaultValue(newCol.getDefaultValue());
                }
            }
            result.getChanges().add(change);
        }
    }

    private CreateTableChange buildCreateTable(String tableName, IEntityModel entity) {
        CreateTableChange change = new CreateTableChange();
        change.setId("gen-create-table-" + tableName);
        change.setName(tableName);
        change.setType(CreateTableExecutor.CHANGE_TYPE);
        List<ColumnDefinition> cols = new ArrayList<>();
        for (IColumnModel col : entity.getColumns()) {
            cols.add(buildColumnDefinition(col));
        }
        change.setColumns(cols);
        return change;
    }

    private ColumnDefinition buildColumnDefinition(IColumnModel col) {
        ColumnDefinition def = new ColumnDefinition();
        def.setName(col.getCode());
        StdSqlType type = col.getStdSqlType();
        if (type != null) {
            def.setType(type);
        }
        def.setSize(col.getPrecision());
        def.setDecimalDigits(col.getScale());
        def.setNullable(!col.isMandatory());
        def.setPrimaryKey(col.isPrimary());
        def.setDefaultValue(col.getDefaultValue());
        return def;
    }

    private Map<String, IEntityModel> indexByTableName(OrmModel model) {
        Map<String, IEntityModel> map = new LinkedHashMap<>();
        if (model == null) {
            return map;
        }
        for (IEntityModel entity : model.getEntities()) {
            String tableName = entity.getTableName();
            if (!StringHelper.isBlank(tableName)) {
                map.put(tableName, entity);
            }
        }
        return map;
    }

    private IColumnModel findByName(List<IColumnModel> columns, String code) {
        for (IColumnModel col : columns) {
            if (col.getCode().equals(code)) {
                return col;
            }
        }
        return null;
    }

    private boolean valueEquals(Object a, Object b) {
        return a == null ? b == null : a.equals(b);
    }

    /**
     * Serializes the generated changes into a loadable migration.xml string.
     */
    public String toMigrationXml(MigrationGenerationResult result, String version) {
        io.nop.db.migration.model.DbMigrationModel model = new io.nop.db.migration.model.DbMigrationModel();
        model.setVersion(version);
        model.setAuthor("gen-migration");
        model.setDescription("generated from ORM model diff; human review required");
        model.setChangeset(result.getChanges());
        XNode node = DslModelHelper.dslModelToXNode("/nop/schema/db-migration/migration.xdef", model);
        return node.xml();
    }
}
