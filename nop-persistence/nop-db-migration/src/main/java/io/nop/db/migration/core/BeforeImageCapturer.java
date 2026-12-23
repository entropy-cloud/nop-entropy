/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.beans.TreeBean;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.api.core.beans.query.QueryFieldBean;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.commons.util.StringHelper;
import io.nop.dao.DaoErrors;
import io.nop.dao.api.QuerySpaceEnv;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dataset.IDataFieldMeta;
import io.nop.dataset.IDataSetMeta;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.api.BeforeImageAspect;
import io.nop.db.migration.api.BeforeImageColumn;
import io.nop.db.migration.api.BeforeImageData;
import io.nop.db.migration.api.BeforeImageDocument;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.BeforeImageValue;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DeleteDataChange;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropIndexChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.DropViewChange;
import io.nop.db.migration.model.InsertColumnModel;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.UpdateColumnModel;
import io.nop.db.migration.model.UpdateDataChange;
import io.nop.orm.IOrmTemplate;
import io.nop.orm.eql.eval.SqlExprTransformHelper;
import io.nop.orm.model.IColumnModel;
import io.nop.orm.model.IEntityModel;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_QUERY_SPACE_MISMATCH;

/**
 * Captures the before-image of one change that is about to execute (plan D4/D6).
 *
 * <p>It runs after the {@code RUNNING} intent row and after the guard proved the effect
 * absent, before the statement. Sources are strictly graded: column types come from
 * {@code IJdbcTemplate.getTableMeta} ({@code IDataSetMeta} / {@code IDataFieldMeta}), data
 * rows come from {@code IOrmTemplate} entity queries, and anything else (nullable,
 * precision, default, comment, primary-key mark, index/view/foreign-key definitions) is an
 * explicit {@code UNAVAILABLE} naming {@code ISchemaMetaProvider} as the required source.
 * Nothing is reconstructed from the current database beyond those reads.</p>
 *
 * <p>A missing source, an exceeded limit or an unreadable value is recorded as a typed
 * {@code NOT_CAPTURED} and the migration continues: capture is rollback evidence, not a
 * precondition of apply. Only a ledger write failure escapes (the row then stays
 * {@code RUNNING}, design 04 §4.3); a content that the database rejects as too long is
 * mapped from the typed nop-dao error to {@code NOT_CAPTURED}, never to an apply failure.</p>
 */
public final class BeforeImageCapturer {

    public static final String SOURCE_SCHEMA_META = "ISchemaMetaProvider";
    public static final String SOURCE_ORM = "IOrmTemplate";

    public static final String ASPECT_TABLE_EXISTS = "table.exists";
    public static final String ASPECT_TABLE_COLUMNS = "table.columns";
    public static final String ASPECT_DATA_ROWS = "data.rows";

    private final MigrationContext context;
    private final MigrationCommandSession session;
    private final MigrationHandlerRegistry handlers;
    private final IJdbcTemplate jdbcTemplate;
    private final String querySpace;
    private final IDialect dialect;
    private final IOrmTemplate ormTemplate;
    private final BeforeImageLimits limits;

    public BeforeImageCapturer(MigrationContext context, MigrationCommandSession session,
                               MigrationHandlerRegistry handlers) {
        this.context = context;
        this.session = session;
        this.handlers = handlers;
        this.jdbcTemplate = context == null ? null : context.getJdbcTemplate();
        this.querySpace = context == null ? "default" : MigrationQuerySpaceOrder.normalize(context.getQuerySpace());
        this.dialect = context == null ? null : context.getDialect();
        this.ormTemplate = session == null ? null : session.getOrmTemplate();
        this.limits = session == null
                ? new BeforeImageLimits(BeforeImageLimits.DEFAULT_MAX_ROWS,
                BeforeImageLimits.DEFAULT_MAX_BYTES, BeforeImageLimits.DEFAULT_MAX_BYTES)
                : session.getCaptureLimits();
    }

    /**
     * Decides, captures and stores the before-image of one change. It writes nothing when the
     * policy does not select the change.
     */
    public void captureAndStore(MigrationLedgerStore store, NopDbMigrationChange changeRow,
                                DbChangeModel change, String version, int changeOrder) {
        IMigrationChangeHandler handler = handlers == null ? null : handlers.get(change.getType());
        if (handler == null) {
            return;
        }
        ChangeDeclarations declarations = handler.getDeclarations();
        BeforeImageRequirement requirement = declarations.getBeforeImageRequirement();
        if (!session.getCapturePolicy().selects(requirement, declarations.getReversibility())) {
            return;
        }

        Capture capture;
        try {
            BeforeImageDocument document = capture(change, requirement, version,
                    changeRow.getAttempt() == null ? 0 : changeRow.getAttempt());
            capture = classify(document, requirement);
            if (capture.content != null) {
                int bytes = capture.content.getBytes(StandardCharsets.UTF_8).length;
                int limit = limits.contentLimitBytes();
                if (bytes > limit) {
                    capture = Capture.notCaptured("the serialized before-image is " + bytes
                            + " byte(s), above the limit of " + limit + " (max-bytes="
                            + limits.getMaxBytes() + ", known dialect capacity="
                            + limits.getClobCapacityBytes() + ")");
                }
            }
        } catch (RuntimeException e) {
            if (MigrationLockSession.isLockLost(e)) {
                throw NopException.adapt(e);
            }
            // capture is evidence: a read failure never fails the migration, but it is
            // always recorded with a typed reason (never a silent skip)
            capture = Capture.notCaptured("the before-image capture read failed: " + errorCode(e));
        }

        storeCapture(store, changeRow, capture);
    }

    private void storeCapture(MigrationLedgerStore store, NopDbMigrationChange changeRow, Capture capture) {
        try {
            store.updateBeforeImage(changeRow, capture.status, capture.kind, capture.reason, capture.content);
        } catch (NopException writeFailure) {
            if (isDataTooLong(writeFailure)) {
                // capacity, not a storage failure: record NOT_CAPTURED, keep applying
                store.updateBeforeImage(changeRow, "NOT_CAPTURED", null,
                        "the dialect rejected the before-image as too long for its CLOB capacity",
                        null);
                return;
            }
            throw writeFailure;
        }
    }

    // ------------------------------------------------------------------
    // capture
    // ------------------------------------------------------------------

    private BeforeImageDocument capture(DbChangeModel change, BeforeImageRequirement requirement,
                                        String version, int applyAttempt) {
        assertQuerySpaceIdentity();
        BeforeImageDocument.Builder builder = BeforeImageDocument.newBuilder(
                BeforeImageDocumentCodec.FORMAT_VERSION, version, applyAttempt, change.getId(),
                change.getType());

        if (requirement == BeforeImageRequirement.STRUCTURE
                || requirement == BeforeImageRequirement.STRUCTURE_AND_DATA) {
            builder.aspects(captureStructure(change));
        }
        if (requirement == BeforeImageRequirement.DATA
                || requirement == BeforeImageRequirement.STRUCTURE_AND_DATA) {
            DataCapture data = captureData(change);
            if (data.data != null) {
                builder.data(data.data);
            }
            if (data.unavailable != null) {
                builder.aspect(data.unavailable);
            }
        }
        return builder.build();
    }

    private void assertQuerySpaceIdentity() {
        String current = QuerySpaceEnv.getQuerySpaceOrDefault();
        if (!querySpace.equals(current)) {
            throw new NopException(ERR_DB_MIGRATION_QUERY_SPACE_MISMATCH)
                    .param(ARG_QUERY_SPACE, querySpace)
                    .param(ARG_ACTUAL, current)
                    .param(ARG_DETAIL, "the before-image ORM read must stay in the command querySpace");
        }
    }

    // ------------------------------------------------------------------
    // structure
    // ------------------------------------------------------------------

    private List<BeforeImageAspect> captureStructure(DbChangeModel change) {
        List<BeforeImageAspect> aspects = new ArrayList<>();
        if (change instanceof DropViewChange) {
            DropViewChange dropView = (DropViewChange) change;
            aspects.add(BeforeImageAspect.captured("view.name", dropView.getName()));
            aspects.add(BeforeImageAspect.unavailable("view.definition",
                    "the definition of a dropped view is not available from IDataSetMeta",
                    SOURCE_SCHEMA_META));
            return aspects;
        }

        String tableName = tableNameOf(change);
        if (tableName == null) {
            return aspects;
        }
        if (!jdbcTemplate.existsTable(querySpace, tableName)) {
            aspects.add(BeforeImageAspect.unavailable(ASPECT_TABLE_EXISTS,
                    "the table [" + tableName + "] does not exist", null));
            return aspects;
        }
        aspects.add(BeforeImageAspect.captured(ASPECT_TABLE_EXISTS, "true"));
        IDataSetMeta meta = jdbcTemplate.getTableMeta(querySpace, tableName);
        List<String> columnNames = new ArrayList<>();
        for (IDataFieldMeta field : meta.getFieldMetas()) {
            columnNames.add(field.getFieldName());
        }
        aspects.add(BeforeImageAspect.captured(ASPECT_TABLE_COLUMNS, String.join(",", columnNames)));

        String columnName = columnNameOf(change);
        if (columnName != null) {
            IDataFieldMeta field = findField(meta, columnName);
            aspects.add(field == null
                    ? BeforeImageAspect.unavailable("column:" + columnName + ":type",
                    "the column [" + columnName + "] does not exist", null)
                    : BeforeImageAspect.captured("column:" + columnName + ":type",
                    field.getStdSqlType().name()));
            for (String aspect : new String[]{"nullable", "default", "size", "precision",
                    "comment", "primaryKey"}) {
                aspects.add(BeforeImageAspect.unavailable("column:" + columnName + ":" + aspect,
                        "IDataFieldMeta exposes only the field name, StdSqlType and StdDataType",
                        SOURCE_SCHEMA_META));
            }
        }

        if (change instanceof DropIndexChange) {
            DropIndexChange dropIndex = (DropIndexChange) change;
            aspects.add(BeforeImageAspect.unavailable("index:" + dropIndex.getName() + ":definition",
                    "the definition of a dropped index is not available from the current metadata",
                    SOURCE_SCHEMA_META));
        }
        return aspects;
    }

    private static IDataFieldMeta findField(IDataSetMeta meta, String columnName) {
        for (IDataFieldMeta field : meta.getFieldMetas()) {
            if (field.getFieldName().equalsIgnoreCase(columnName)) {
                return field;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // data
    // ------------------------------------------------------------------

    private DataCapture captureData(DbChangeModel change) {
        if (ormTemplate == null) {
            return DataCapture.unavailable("no ORM runtime was supplied by the entry point", SOURCE_ORM);
        }
        String tableName = tableNameOf(change);
        if (tableName == null) {
            return DataCapture.unavailable("the change has no table to read", SOURCE_ORM);
        }
        IEntityModel entityModel = ormTemplate.getOrmModel().getEntityModelByTableName(tableName);
        if (entityModel == null && dialect != null) {
            entityModel = ormTemplate.getOrmModel().getEntityModelByTableName(
                    dialect.normalizeTableName(tableName));
        }
        if (entityModel == null) {
            return DataCapture.unavailable("no ORM entity mapping exists for table [" + tableName + "]",
                    SOURCE_ORM);
        }

        Projection projectionResult = projection(change, entityModel);
        if (projectionResult.columns == null) {
            return DataCapture.unavailable(projectionResult.reason, SOURCE_ORM);
        }
        List<IColumnModel> projection = projectionResult.columns;
        for (IColumnModel column : projection) {
            if (!BeforeImageValues.isSupported(column.getStdSqlType())) {
                return DataCapture.unavailable("the column [" + column.getName() + "] has type "
                        + column.getStdSqlType() + ", which can not be captured faithfully", SOURCE_ORM);
            }
        }

        if (change instanceof InsertDataChange) {
            // the row does not exist yet: the forward values are the only source of its
            // identity, and the ORM metadata gives the primary-key columns
            return captureInsertedRow((InsertDataChange) change, entityModel, tableName, projection);
        }

        TreeBean filter;
        try {
            filter = filter(change, entityModel);
        } catch (LegacyPredicateException e) {
            return DataCapture.unavailable("the where predicate is legacy SQL text, not an EQL "
                    + "expression: the affected row identity can not be derived", SOURCE_ORM);
        }
        QueryBean query = new QueryBean();
        query.setSourceName(entityModel.getName());
        List<QueryFieldBean> fields = new ArrayList<>(projection.size());
        for (IColumnModel column : projection) {
            fields.add(QueryFieldBean.forField(column.getName()));
        }
        query.setFields(fields);
        query.setFilter(filter);
        query.setLimit(limits.getMaxRows() + 1);

        List<Map<String, Object>> rows;
        try {
            rows = ormTemplate.findListByQuery(query);
        } catch (RuntimeException e) {
            if (MigrationLockSession.isLockLost(e)) {
                throw NopException.adapt(e);
            }
            return DataCapture.unavailable("the ORM read failed: " + errorCode(e), SOURCE_ORM);
        }
        if (rows.size() > limits.getMaxRows()) {
            return DataCapture.unavailable("the row limit of " + limits.getMaxRows()
                    + " was exceeded (bounded query with max-rows+1)", SOURCE_ORM);
        }

        List<BeforeImageColumn> columns = new ArrayList<>(projection.size());
        for (IColumnModel column : projection) {
            columns.add(new BeforeImageColumn(column.getName(), column.getCode(),
                    column.getStdSqlType()));
        }
        List<String> keyColumns = new ArrayList<>();
        for (IColumnModel column : entityModel.getPkColumns()) {
            keyColumns.add(column.getName());
        }
        List<List<BeforeImageValue>> capturedRows = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            List<BeforeImageValue> values = new ArrayList<>(projection.size());
            for (IColumnModel column : projection) {
                Object value = row.get(column.getName());
                values.add(new BeforeImageValue(column.getStdSqlType(),
                        BeforeImageValues.encode(column.getStdSqlType(), value)));
            }
            capturedRows.add(values);
        }
        return DataCapture.of(new BeforeImageData(tableName, entityModel.getName(), columns,
                keyColumns, capturedRows, capturedRows.size()));
    }

    private DataCapture captureInsertedRow(InsertDataChange insert, IEntityModel entityModel,
                                           String tableName, List<IColumnModel> projection) {
        List<BeforeImageValue> values = new ArrayList<>(projection.size());
        for (IColumnModel column : projection) {
            InsertColumnModel declared = null;
            for (InsertColumnModel candidate : insert.getColumns()) {
                if (column.getName().equalsIgnoreCase(candidate.getName())
                        || column.getCode().equalsIgnoreCase(candidate.getName())) {
                    declared = candidate;
                    break;
                }
            }
            Object raw = declared == null ? null : declaredColumnValue(declared);
            if (raw == null && isKeyColumn(entityModel, column)) {
                return DataCapture.unavailable("the insert declares the primary key column ["
                        + column.getName() + "] with a null value", SOURCE_ORM);
            }
            Object typed = raw == null ? null
                    : io.nop.api.core.convert.ConvertHelper.convertTo(
                    column.getStdSqlType().getStdDataType().getJavaClass(), raw,
                    err -> new NopException(err));
            values.add(new BeforeImageValue(column.getStdSqlType(),
                    BeforeImageValues.encode(column.getStdSqlType(), typed)));
        }
        List<BeforeImageColumn> columns = new ArrayList<>(projection.size());
        for (IColumnModel column : projection) {
            columns.add(new BeforeImageColumn(column.getName(), column.getCode(),
                    column.getStdSqlType()));
        }
        List<String> keyColumns = new ArrayList<>();
        for (IColumnModel column : entityModel.getPkColumns()) {
            keyColumns.add(column.getName());
        }
        return DataCapture.of(new BeforeImageData(tableName, entityModel.getName(), columns,
                keyColumns, List.of(values), 1));
    }

    private static boolean isKeyColumn(IEntityModel entityModel, IColumnModel column) {
        for (IColumnModel pk : entityModel.getPkColumns()) {
            if (pk.getName().equals(column.getName())) {
                return true;
            }
        }
        return false;
    }

    private static Object declaredColumnValue(InsertColumnModel column) {
        if (column.getValueNumeric() != null) {
            return column.getValueNumeric();
        }
        if (column.getValueBoolean() != null) {
            return column.getValueBoolean();
        }
        if (column.getValueDate() != null) {
            return column.getValueDate();
        }
        return column.getValue();
    }

    /**
     * The minimal column projection (plan D3): {@code update} = updated columns + PK,
     * {@code delete} = every column, {@code dropColumn} = dropped column + PK,
     * {@code insert} = PK columns. It returns {@code null} with {@link #projectionReason}
     * when the projection can not be determined.
     */
    private Projection projection(DbChangeModel change, IEntityModel entityModel) {
        Set<String> names = new LinkedHashSet<>();
        if (change instanceof UpdateDataChange) {
            for (UpdateColumnModel column : ((UpdateDataChange) change).getColumns()) {
                names.add(column.getName());
            }
            addKeyColumns(names, entityModel);
        } else if (change instanceof DeleteDataChange) {
            for (IColumnModel column : entityModel.getColumns()) {
                names.add(column.getName());
            }
        } else if (change instanceof InsertDataChange) {
            Set<String> declared = new LinkedHashSet<>();
            for (InsertColumnModel column : ((InsertDataChange) change).getColumns()) {
                declared.add(column.getName());
            }
            for (IColumnModel pk : entityModel.getPkColumns()) {
                if (!declared.contains(pk.getName()) && !declared.contains(pk.getCode())) {
                    return Projection.rejected("the insert does not declare the primary key column ["
                            + pk.getName() + "]: the inserted row has a generated key");
                }
            }
            addKeyColumns(names, entityModel);
        } else if (change instanceof DropColumnChange) {
            names.add(((DropColumnChange) change).getColumnName());
            addKeyColumns(names, entityModel);
        } else if (change instanceof DropTableChange) {
            for (IColumnModel column : entityModel.getColumns()) {
                names.add(column.getName());
            }
        } else {
            return Projection.rejected("the change type [" + change.getType()
                    + "] has no data projection");
        }

        List<IColumnModel> projection = new ArrayList<>();
        for (String name : names) {
            IColumnModel column = findColumn(entityModel, name);
            if (column == null) {
                return Projection.rejected("the column [" + name + "] is not mapped by entity "
                        + entityModel.getName());
            }
            projection.add(column);
        }
        if (projection.isEmpty()) {
            return Projection.rejected("the projection is empty");
        }
        return Projection.of(projection);
    }

    private static IColumnModel findColumn(IEntityModel entityModel, String name) {
        if (name == null) {
            return null;
        }
        for (IColumnModel column : entityModel.getColumns()) {
            if (name.equalsIgnoreCase(column.getName()) || name.equalsIgnoreCase(column.getCode())) {
                return column;
            }
        }
        return null;
    }

    private static void addKeyColumns(Set<String> names, IEntityModel entityModel) {
        for (IColumnModel pk : entityModel.getPkColumns()) {
            names.add(pk.getName());
        }
    }

    private TreeBean filter(DbChangeModel change, IEntityModel entityModel) {
        if (change instanceof UpdateDataChange) {
            return eqlFilter(((UpdateDataChange) change).getWhere());
        }
        if (change instanceof DeleteDataChange) {
            return eqlFilter(((DeleteDataChange) change).getWhere());
        }
        // dropColumn / dropTable: every row, bounded by the limit
        return null;
    }

    private TreeBean eqlFilter(String where) {
        if (StringHelper.isBlank(where)) {
            return null;
        }
        if (context != null && context.getParseMode() == MigrationParseMode.LEGACY) {
            throw new LegacyPredicateException();
        }
        try {
            return SqlExprTransformHelper.parseSqlToFilter(null, where);
        } catch (RuntimeException e) {
            // a legacy SQL predicate is not EQL: the row identity can not be derived from it
            throw new LegacyPredicateException();
        }
    }

    /** Signals a predicate the capture can not turn into an ORM filter (legacy SQL text). */
    private static final class LegacyPredicateException extends RuntimeException {
    }

    // ------------------------------------------------------------------
    // result classification
    // ------------------------------------------------------------------

    private Capture classify(BeforeImageDocument document, BeforeImageRequirement requirement) {
        boolean structureCaptured = false;
        String firstUnavailable = null;
        for (BeforeImageAspect aspect : document.getAspects()) {
            if (aspect.getStatus() == BeforeImageAspect.Status.CAPTURED) {
                structureCaptured = true;
            } else if (firstUnavailable == null) {
                firstUnavailable = aspect.getName() + ": " + aspect.getReason();
            }
        }
        boolean dataCaptured = document.getData() != null;
        if (!structureCaptured && !dataCaptured) {
            return Capture.notCaptured("no before-image aspect could be captured"
                    + (firstUnavailable == null ? "" : ": " + firstUnavailable));
        }
        String kind;
        if (dataCaptured && structureCaptured) {
            kind = BeforeImageRequirement.STRUCTURE_AND_DATA.name();
        } else if (dataCaptured) {
            kind = BeforeImageRequirement.DATA.name();
        } else {
            kind = BeforeImageRequirement.STRUCTURE.name();
        }
        return Capture.captured(kind, BeforeImageDocumentCodec.encode(document));
    }

    private static String errorCode(Throwable error) {
        if (error instanceof NopException) {
            String code = ((NopException) error).getErrorCode();
            if (code != null) {
                return code;
            }
        }
        return error.getClass().getSimpleName();
    }

    private static boolean isDataTooLong(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof NopException) {
                NopException nop = (NopException) current;
                if (DaoErrors.ERR_SQL_DATA_EXCEPTION.getErrorCode().equals(nop.getErrorCode())) {
                    return true;
                }
                Object sqlState = nop.getParam(DaoErrors.ARG_SQL_STATE);
                if (sqlState != null && String.valueOf(sqlState).startsWith("22")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    private static String tableNameOf(DbChangeModel change) {
        if (change instanceof DropTableChange) {
            return ((DropTableChange) change).getName();
        }
        if (change instanceof DropColumnChange) {
            return ((DropColumnChange) change).getTableName();
        }
        if (change instanceof AlterColumnChange) {
            return ((AlterColumnChange) change).getTableName();
        }
        if (change instanceof DropIndexChange) {
            return ((DropIndexChange) change).getTableName();
        }
        if (change instanceof InsertDataChange) {
            return ((InsertDataChange) change).getTableName();
        }
        if (change instanceof UpdateDataChange) {
            return ((UpdateDataChange) change).getTableName();
        }
        if (change instanceof DeleteDataChange) {
            return ((DeleteDataChange) change).getTableName();
        }
        return null;
    }

    private static String columnNameOf(DbChangeModel change) {
        if (change instanceof DropColumnChange) {
            return ((DropColumnChange) change).getColumnName();
        }
        if (change instanceof AlterColumnChange) {
            return ((AlterColumnChange) change).getColumnName();
        }
        return null;
    }

    // ------------------------------------------------------------------
    // small carriers
    // ------------------------------------------------------------------

    private static final class Capture {
        final String status;
        final String kind;
        final String reason;
        final String content;

        private Capture(String status, String kind, String reason, String content) {
            this.status = status;
            this.kind = kind;
            this.reason = reason;
            this.content = content;
        }

        static Capture captured(String kind, String content) {
            return new Capture("CAPTURED", kind, null, content);
        }

        static Capture notCaptured(String reason) {
            return new Capture("NOT_CAPTURED", null, reason, null);
        }
    }

    private static final class DataCapture {
        final BeforeImageData data;
        final BeforeImageAspect unavailable;

        private DataCapture(BeforeImageData data, BeforeImageAspect unavailable) {
            this.data = data;
            this.unavailable = unavailable;
        }

        static DataCapture of(BeforeImageData data) {
            return new DataCapture(data, null);
        }

        static DataCapture unavailable(String reason, String requiredSource) {
            return new DataCapture(null,
                    BeforeImageAspect.unavailable(ASPECT_DATA_ROWS, reason, requiredSource));
        }
    }

    private static final class Projection {
        final List<IColumnModel> columns;
        final String reason;

        private Projection(List<IColumnModel> columns, String reason) {
            this.columns = columns;
            this.reason = reason;
        }

        static Projection of(List<IColumnModel> columns) {
            return new Projection(columns, null);
        }

        static Projection rejected(String reason) {
            return new Projection(null, reason);
        }
    }
}
