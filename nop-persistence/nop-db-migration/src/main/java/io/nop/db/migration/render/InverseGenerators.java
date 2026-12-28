/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.convert.ConvertHelper;
import io.nop.commons.type.StdSqlType;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.BeforeImageData;
import io.nop.db.migration.api.BeforeImageDocument;
import io.nop.db.migration.api.BeforeImageValue;
import io.nop.db.migration.api.InverseChangeContext;
import io.nop.db.migration.api.InverseEvidence;
import io.nop.db.migration.core.BeforeImageValues;
import io.nop.db.migration.core.InverseDataChange;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.UpdateColumnModel;
import io.nop.db.migration.model.UpdateDataChange;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropIndexChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.DropViewChange;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.model.ScriptChange;
import io.nop.db.migration.model.LoadDataChange;

import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_REASON;
import static io.nop.db.migration.DbMigrationErrors.ARG_REQUIRED_EVIDENCE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVERSE_NOT_GENERATABLE;

/**
 * The inverse generator implementations attached to the handlers (plan D1/D3).
 *
 * <p>They are plain static functions referenced by each handler's
 * {@code getInverseGenerator()}; there is no type-to-generator map. Every generator either
 * returns an ordinary change model or raises the typed
 * {@code ERR_DB_MIGRATION_INVERSE_NOT_GENERATABLE} rejection with the reason and the
 * required evidence. None returns {@code null} or an empty result.</p>
 */
final class InverseGenerators {

    private InverseGenerators() {
    }

    // ------------------------------------------------------------------
    // WI23 D4: the declared-reversible script change
    // ------------------------------------------------------------------

    /**
     * The inverse of a script change is its {@code <compensate>} body wrapped into a
     * generated {@code inv:<id>} script change. A script without compensate has no
     * inverse: the typed rejection carries the evidence the rollback judgment table
     * needs ("script declares no compensate").
     */
    static DbChangeModel script(InverseChangeContext context) {
        ScriptChange forward = (ScriptChange) context.getForwardChange();
        if (forward.getCompensate() == null) {
            throw rejection(context, InverseEvidence.FORWARD_PROPERTIES,
                    "the script change declares no <compensate>: it is not reversible");
        }
        ScriptChange inverse = init(new ScriptChange(), context, ChangeTypes.SCRIPT);
        inverse.setBody(forward.getCompensate());
        return inverse;
    }

    /**
     * v3 WI1: the inverse of a {@code <loadData>} is a loadData change in compensation
     * mode that deletes the rows addressed by {@code deleteKey}. Without deleteKey
     * the change is not reversible and the generator rejects with typed evidence.
     */
    static DbChangeModel loadData(InverseChangeContext context) {
        LoadDataChange forward = (LoadDataChange) context.getForwardChange();
        if (forward.getDeleteKey() == null || forward.getDeleteKey().trim().isEmpty()) {
            throw rejection(context, InverseEvidence.FORWARD_PROPERTIES,
                    "the loadData change declares no deleteKey: it is not reversible");
        }
        LoadDataChange inverse = init(new LoadDataChange(), context, ChangeTypes.LOAD_DATA);
        inverse.setTableName(forward.getTableName());
        inverse.setFile(forward.getFile());
        inverse.setCharset(forward.getCharset());
        inverse.setSeparator(forward.getSeparator());
        inverse.setQuoteChar(forward.getQuoteChar());
        inverse.setHeader(forward.isHeader());
        inverse.setRelativeToMigrationFile(forward.isRelativeToMigrationFile());
        inverse.setBatchSize(forward.getBatchSize());
        inverse.setMaxBytes(forward.getMaxBytes());
        inverse.setMaxRows(forward.getMaxRows());
        inverse.setDeleteKey(forward.getDeleteKey());
        inverse.setDryRun(forward.getDryRun());
        inverse.setColumns(forward.getColumns());
        inverse.setCompensation(true);
        return inverse;
    }

    // ------------------------------------------------------------------
    // EXACT: the forward change carries every value the inverse needs
    // ------------------------------------------------------------------

    static DbChangeModel renameTable(InverseChangeContext context) {
        RenameTableChange forward = (RenameTableChange) context.getForwardChange();
        RenameTableChange inverse = init(new RenameTableChange(), context, ChangeTypes.RENAME_TABLE);
        inverse.setSchemaName(forward.getSchemaName());
        inverse.setOldTableName(forward.getNewTableName());
        inverse.setNewTableName(forward.getOldTableName());
        return inverse;
    }

    static DbChangeModel renameColumn(InverseChangeContext context) {
        RenameColumnChange forward = (RenameColumnChange) context.getForwardChange();
        RenameColumnChange inverse = init(new RenameColumnChange(), context, ChangeTypes.RENAME_COLUMN);
        inverse.setSchemaName(forward.getSchemaName());
        inverse.setTableName(forward.getTableName());
        inverse.setColumnName(forward.getNewColumnName());
        inverse.setNewColumnName(forward.getColumnName());
        return inverse;
    }

    static DbChangeModel createIndex(InverseChangeContext context) {
        CreateIndexChange forward = (CreateIndexChange) context.getForwardChange();
        DropIndexChange inverse = init(new DropIndexChange(), context, ChangeTypes.DROP_INDEX);
        inverse.setSchemaName(forward.getSchemaName());
        inverse.setTableName(forward.getTableName());
        inverse.setName(forward.getName());
        return inverse;
    }

    static DbChangeModel createView(InverseChangeContext context) {
        CreateViewChange forward = (CreateViewChange) context.getForwardChange();
        DropViewChange inverse = init(new DropViewChange(), context, ChangeTypes.DROP_VIEW);
        inverse.setSchemaName(forward.getSchemaName());
        inverse.setName(forward.getName());
        return inverse;
    }

    // ------------------------------------------------------------------
    // LOSSY: structure is restored, data is not
    // ------------------------------------------------------------------

    static DbChangeModel createTable(InverseChangeContext context) {
        CreateTableChange forward = (CreateTableChange) context.getForwardChange();
        DropTableChange inverse = init(new DropTableChange(), context, ChangeTypes.DROP_TABLE);
        inverse.setSchemaName(forward.getSchemaName());
        inverse.setName(forward.getName());
        return inverse;
    }

    static DbChangeModel addColumn(InverseChangeContext context) {
        AddColumnChange forward = (AddColumnChange) context.getForwardChange();
        List<ColumnDefinition> columns = forward.getColumns();
        if (columns == null || columns.size() != 1) {
            return reject(context, InverseEvidence.FORWARD_PROPERTIES,
                    "addColumn declares " + (columns == null ? 0 : columns.size())
                            + " column(s): one forward position has exactly one inverse change "
                            + "and no composite inverse is implemented");
        }
        ColumnDefinition column = columns.get(0);
        if (column.getName() == null || column.getName().isEmpty()) {
            return reject(context, InverseEvidence.FORWARD_PROPERTIES,
                    "the added column has no name, so the inverse dropColumn has no target");
        }
        DropColumnChange inverse = init(new DropColumnChange(), context, ChangeTypes.DROP_COLUMN);
        inverse.setSchemaName(forward.getSchemaName());
        inverse.setTableName(forward.getTableName());
        inverse.setColumnName(column.getName());
        return inverse;
    }

    // ------------------------------------------------------------------
    // CONDITIONAL: no source for the changed aspects in this work item
    // ------------------------------------------------------------------

    static DbChangeModel dropColumn(InverseChangeContext context) {
        return reject(context, InverseEvidence.BEFORE_IMAGE_STRUCTURE,
                "the dropped column definition can not be reconstructed: nullable, default, size, "
                        + "precision, comment and primary-key mark are not readable from the "
                        + "available metadata");
    }

    static DbChangeModel alterColumn(InverseChangeContext context) {
        AlterColumnChange forward = (AlterColumnChange) context.getForwardChange();
        if (forward.getNewSize() != null || forward.getNewDecimalDigits() != null
                || forward.getNewNullable() != null || forward.getNewRemark() != null
                || forward.getNewDefaultValue() != null || forward.getNewDefaultString() != null
                || forward.getNewDefaultNumeric() != null || forward.getNewDefaultBoolean() != null
                || forward.getNewDefaultDate() != null || forward.getNewDefaultDateTime() != null) {
            return reject(context, InverseEvidence.BEFORE_IMAGE_STRUCTURE,
                    "the alterColumn sets size / precision / nullable / default / comment: their old "
                            + "values are not readable from the available metadata");
        }
        boolean rename = forward.getNewColumnName() != null;
        boolean retype = forward.getNewType() != null;
        if (!rename && !retype) {
            return reject(context, InverseEvidence.FORWARD_PROPERTIES,
                    "the alterColumn sets neither a new column name nor a new type: there is no "
                            + "invertible aspect");
        }
        AlterColumnChange inverse = init(new AlterColumnChange(), context, ChangeTypes.ALTER_COLUMN);
        inverse.setSchemaName(forward.getSchemaName());
        inverse.setTableName(forward.getTableName());
        inverse.setColumnName(rename ? forward.getNewColumnName() : forward.getColumnName());
        if (rename) {
            inverse.setNewColumnName(forward.getColumnName());
        }
        if (retype) {
            BeforeImageDocument document = content(context);
            String oldType = document == null ? null
                    : document.aspectValue("column:" + forward.getColumnName() + ":type");
            if (oldType == null) {
                return reject(context, InverseEvidence.BEFORE_IMAGE_STRUCTURE,
                        "the old type of column " + forward.getColumnName()
                                + " was not captured: a captured structure before-image is required");
            }
            inverse.setNewType(StdSqlType.valueOf(oldType));
        }
        return inverse;
    }

    static DbChangeModel dropIndex(InverseChangeContext context) {
        return reject(context, InverseEvidence.SCHEMA_META_PROVIDER,
                "the definition of a dropped index is not available from the current metadata");
    }

    static DbChangeModel dropView(InverseChangeContext context) {
        return reject(context, InverseEvidence.SCHEMA_META_PROVIDER,
                "the body of a dropped view is not available from the current metadata");
    }

    static DbChangeModel insertData(InverseChangeContext context) {
        BeforeImageData data = singleRowData(context);
        InverseDataChange inverse = init(new InverseDataChange(InverseDataChange.Kind.DELETE),
                context, InverseDataChange.TYPE_DELETE);
        inverse.setTableName(data.getTableName());
        for (InverseDataChange.ColumnValue key : keyValues(data)) {
            inverse.addKeyValue(key);
        }
        if (inverse.getKeyValues().isEmpty()) {
            return reject(context, InverseEvidence.ORM_MODEL,
                    "the captured row has no primary-key columns: the row identity is unknown");
        }
        return inverse;
    }

    static DbChangeModel updateData(InverseChangeContext context) {
        UpdateDataChange forward = (UpdateDataChange) context.getForwardChange();
        BeforeImageData data = singleRowData(context);
        List<BeforeImageValue> row = data.getRows().get(0);
        InverseDataChange inverse = init(new InverseDataChange(InverseDataChange.Kind.UPDATE),
                context, InverseDataChange.TYPE_UPDATE);
        inverse.setTableName(data.getTableName());

        for (int i = 0; i < data.getColumns().size(); i++) {
            String column = data.getColumns().get(i).getName();
            String code = data.getColumns().get(i).getCode();
            StdSqlType type = data.getColumns().get(i).getStdSqlType();
            Object oldValue = BeforeImageValues.decode(type, row.get(i).getValue());
            boolean key = data.getKeyColumns().contains(column);
            UpdateColumnModel forwardColumn = forwardColumn(forward, column);
            if (key) {
                if (forwardColumn != null) {
                    // the forward change rewrites the key: the predicate uses the new key,
                    // the SET restores the old one
                    inverse.addKeyValue(new InverseDataChange.ColumnValue(code, type,
                            forwardValue(forwardColumn, type)));
                    inverse.addValue(new InverseDataChange.ColumnValue(code, type, oldValue));
                } else {
                    inverse.addKeyValue(new InverseDataChange.ColumnValue(code, type, oldValue));
                }
            } else {
                inverse.addValue(new InverseDataChange.ColumnValue(code, type, oldValue));
            }
        }
        if (inverse.getValues().isEmpty() || inverse.getKeyValues().isEmpty()) {
            return reject(context, InverseEvidence.BEFORE_IMAGE_DATA,
                    "the captured data before-image has no updated value or no primary key");
        }
        return inverse;
    }

    static DbChangeModel deleteData(InverseChangeContext context) {
        BeforeImageData data = singleRowData(context);
        List<BeforeImageValue> row = data.getRows().get(0);
        InverseDataChange inverse = init(new InverseDataChange(InverseDataChange.Kind.INSERT),
                context, InverseDataChange.TYPE_INSERT);
        inverse.setTableName(data.getTableName());
        for (int i = 0; i < data.getColumns().size(); i++) {
            inverse.addValue(new InverseDataChange.ColumnValue(data.getColumns().get(i).getCode(),
                    data.getColumns().get(i).getStdSqlType(),
                    BeforeImageValues.decode(data.getColumns().get(i).getStdSqlType(),
                            row.get(i).getValue())));
        }
        return inverse;
    }

    // ------------------------------------------------------------------
    // before-image data helpers
    // ------------------------------------------------------------------

    private static BeforeImageDocument content(InverseChangeContext context) {
        BeforeImageDocument document = context.readBeforeImageDocument();
        if (document == null) {
            return null;
        }
        return document;
    }

    private static BeforeImageData singleRowData(InverseChangeContext context) {
        BeforeImageDocument document = content(context);
        BeforeImageData data = document == null ? null : document.getData();
        if (data == null) {
            throw rejection(context, InverseEvidence.BEFORE_IMAGE_DATA,
                    "no data before-image was captured for this change");
        }
        if (data.getRows().size() != 1) {
            throw rejection(context, InverseEvidence.BEFORE_IMAGE_DATA,
                    "the data before-image captured " + data.getRows().size()
                            + " row(s): only a single-row inverse is implemented");
        }
        return data;
    }

    private static List<InverseDataChange.ColumnValue> keyValues(BeforeImageData data) {
        List<InverseDataChange.ColumnValue> keys = new java.util.ArrayList<>();
        List<BeforeImageValue> row = data.getRows().get(0);
        for (String key : data.getKeyColumns()) {
            int index = data.columnIndex(key);
            if (index >= 0) {
                keys.add(new InverseDataChange.ColumnValue(data.getColumns().get(index).getCode(),
                        data.getColumns().get(index).getStdSqlType(),
                        BeforeImageValues.decode(data.getColumns().get(index).getStdSqlType(),
                                row.get(index).getValue())));
            }
        }
        return keys;
    }

    private static UpdateColumnModel forwardColumn(UpdateDataChange forward, String column) {
        for (UpdateColumnModel candidate : forward.getColumns()) {
            if (candidate.getName().equalsIgnoreCase(column)) {
                return candidate;
            }
        }
        return null;
    }

    private static Object forwardValue(UpdateColumnModel column, StdSqlType type) {
        Object raw = column.getValueNumeric() != null ? column.getValueNumeric()
                : column.getValueBoolean() != null ? column.getValueBoolean()
                : column.getValueDate() != null ? column.getValueDate() : column.getValue();
        if (raw == null) {
            return null;
        }
        return ConvertHelper.convertTo(type.getStdDataType().getJavaClass(), raw,
                err -> new NopException(err));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static <T extends DbChangeModel> T init(T change, InverseChangeContext context, String type) {
        change.setId(context.getInverseChangeId());
        change.setType(type);
        return change;
    }

    static DbChangeModel reject(InverseChangeContext context, InverseEvidence evidence, String reason) {
        throw rejection(context, evidence, reason);
    }

    static NopException rejection(InverseChangeContext context, InverseEvidence evidence, String reason) {
        return new NopException(ERR_DB_MIGRATION_INVERSE_NOT_GENERATABLE)
                .param(ARG_CHANGE_ID, context.getForwardChange().getId())
                .param(ARG_CHANGE_TYPE, context.getForwardChange().getType())
                .param(ARG_VERSION, context.getVersion())
                .param(ARG_REASON, reason)
                .param(ARG_REQUIRED_EVIDENCE, evidence.name());
    }
}
