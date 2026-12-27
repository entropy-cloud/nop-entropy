/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.diff;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.api.ISchemaMetaProvider;
import io.nop.db.migration.api.MetaAvailability;
import io.nop.db.migration.api.MetaValue;
import io.nop.db.migration.api.SchemaColumnMeta;
import io.nop.db.migration.api.SchemaIndexMeta;
import io.nop.orm.model.OrmColumnModel;
import io.nop.orm.model.OrmEntityModel;
import io.nop.orm.model.OrmIndexColumnModel;
import io.nop.orm.model.OrmIndexModel;
import io.nop.orm.model.OrmModel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SCHEMA_META_LOOKUP_FAILED;

/**
 * Phase 4 deliverable (plan 2681 D7, F2): the H2 projection builder. It reads the
 * migrated database state back <em>independently</em> through H2
 * {@code information_schema} (via {@link ISchemaMetaProvider}, never by replaying the
 * migration files) and builds a <em>restricted projection</em> {@link OrmModel} that
 * carries only the recoverable aspects:
 *
 * <ul>
 *   <li>tables (existence), keyed by tableName</li>
 *   <li>columns (existence, ordinal propId, stdSqlType, nullable)</li>
 *   <li>index sets (name / uniqueness / column sequence)</li>
 * </ul>
 *
 * <p><b>Non-recoverable aspects, explicitly listed and never carried by the projection
 * (WI11 / D7):</b> column default values, column comments, precision/scale, PK
 * membership flags, unique-key constraint identities, and everything not in the list
 * above. Because the projection carries none of them, the aspect-filtered drift diff
 * ({@code tables, columns, nullability, indexes}) cannot compare them; the recoverable
 * {@code columnTypes} aspect is also out of the drift scope because it is bundled with
 * precision/scale, which H2 reports for engine-internal reasons (e.g. INTEGER reports
 * precision 32) and would produce false drift. stdSqlType participation is asserted
 * explicitly by the closed-loop test.</p>
 *
 * <p>Independence: the projection is a function of the live database only. Deleting or
 * rewriting the migration files does not change it (asserted by the closed-loop test).
 * Engine-owned ledger tables and system-generated PK backing indexes
 * ({@code PRIMARY_KEY_*}) are excluded as infrastructure, not schema content.</p>
 */
public class H2SchemaProjector {

    /** Engine-owned infrastructure tables, never schema content of the drifted model. */
    public static final Set<String> LEDGER_TABLES = Set.of(
            "nop_db_migration_history", "nop_db_migration_change",
            "nop_db_migration_ledger_upgrade", "nop_db_migration_lock_lease");

    /** H2 system-generated backing indexes of primary keys. */
    public static final Pattern SYSTEM_INDEX_NAME = Pattern.compile("(PRIMARY_KEY_|SYS_).*");

    private final IJdbcTemplate jdbcTemplate;
    private final ISchemaMetaProvider metaProvider;

    public H2SchemaProjector(IJdbcTemplate jdbcTemplate, ISchemaMetaProvider metaProvider) {
        this.jdbcTemplate = jdbcTemplate;
        this.metaProvider = metaProvider;
    }

    /**
     * Reads every user table back from {@code information_schema} and projects it into
     * the restricted {@link OrmModel}. A probe failure is typed, never an empty model
     * pretending "the database is empty".
     */
    public OrmModel project(String querySpace) {
        List<String> tableNames = readTableNames();
        OrmModel model = new OrmModel();
        List<OrmEntityModel> entities = new ArrayList<>();
        for (String tableName : tableNames) {
            if (LEDGER_TABLES.contains(tableName.toLowerCase())) {
                continue;
            }
        // H2 reports upper-case identifiers; the ORM models spell them lower-case.
        // The structured differ keys entities by tableName and indexes by name, both
        // case-sensitively (OrmModelDiffer normalizes only with an explicit dialect),
        // so the projection normalizes to the model's case.
        entities.add(projectTable(querySpace, tableName.toLowerCase()));
        }
        model.setEntities(entities);
        return model;
    }

    private OrmEntityModel projectTable(String querySpace, String tableName) {
        MetaValue<List<SchemaColumnMeta>> columnAnswer = metaProvider.getColumnMetas(querySpace, tableName);
        if (columnAnswer.getAvailability() != MetaAvailability.AVAILABLE) {
            throw new NopException(ERR_DB_MIGRATION_SCHEMA_META_LOOKUP_FAILED)
                    .param(ARG_DETAIL, "the projection builder could not read the columns of ["
                            + tableName + "] from information_schema (availability="
                            + columnAnswer.getAvailability() + ")");
        }

        Map<String, OrmColumnModel> columnsByCode = new TreeMap<>();
        OrmEntityModel entity = new OrmEntityModel();
        entity.setName("drift." + tableName.toLowerCase());
        entity.setTableName(tableName);
        // the ORM models under drift declare this querySpace; the aspect-filtered
        // differ fails typed on querySpace mismatch
        entity.setQuerySpace(querySpace);

        int ordinal = 1;
        for (SchemaColumnMeta column : columnAnswer.getValue()) {
            if (column.getSqlType().getAvailability() != MetaAvailability.AVAILABLE) {
                throw new NopException(ERR_DB_MIGRATION_SCHEMA_META_LOOKUP_FAILED)
                        .param(ARG_DETAIL, "the projection builder could not map the type of column ["
                                + tableName + "." + column.getColumnName() + "]");
            }
            OrmColumnModel columnModel = new OrmColumnModel();
            columnModel.setName(column.getColumnName().toLowerCase());
            columnModel.setCode(column.getColumnName());
            columnModel.setPropId(ordinal++);
            columnModel.setStdSqlType(column.getSqlType().getValue());
            columnModel.setMandatory(!Boolean.TRUE.equals(column.getNullable().getValue()));
            // non-recoverable aspects are deliberately NOT carried: no default, no
            // comment, no precision/scale, no PK membership flag
            columnsByCode.put(columnModel.getCode(), columnModel);
        }
        entity.setColumns(new ArrayList<>(columnsByCode.values()));

        List<OrmIndexModel> indexes = new ArrayList<>();
        MetaValue<List<SchemaIndexMeta>> indexAnswer = metaProvider.getIndexMetas(querySpace, tableName);
        if (indexAnswer.getAvailability() == MetaAvailability.AVAILABLE) {
            for (SchemaIndexMeta index : indexAnswer.getValue()) {
                if (SYSTEM_INDEX_NAME.matcher(index.getIndexName()).matches()) {
                    continue;
                }
                OrmIndexModel indexModel = new OrmIndexModel();
                indexModel.setName(index.getIndexName().toLowerCase());
                indexModel.setUnique(Boolean.TRUE.equals(index.getUnique().getValue()));
                List<OrmIndexColumnModel> indexColumns = new ArrayList<>();
                for (String columnName : index.getColumnNames().getValue()) {
                    OrmColumnModel columnModel = columnsByCode.get(columnName);
                    if (columnModel == null) {
                        throw new NopException(ERR_DB_MIGRATION_SCHEMA_META_LOOKUP_FAILED)
                                .param(ARG_DETAIL, "index [" + index.getIndexName() + "] references unknown column ["
                                        + columnName + "] of table [" + tableName + "]");
                    }
                    OrmIndexColumnModel indexColumn = new OrmIndexColumnModel();
                    indexColumn.setColumnModel(columnModel);
                    indexColumns.add(indexColumn);
                }
                indexModel.setColumns(indexColumns);
                indexes.add(indexModel);
            }
        }
        entity.setIndexes(indexes);
        return entity;
    }

    /**
     * The single enumeration probe: the user base tables of the H2 PUBLIC schema. The
     * per-table column/index answers come from the {@link ISchemaMetaProvider} on the
     * chain, not from this probe.
     */
    private List<String> readTableNames() {
        try {
            return jdbcTemplate.runWithConnection(new SQL("drift projection table enumeration"),
                    connection -> {
                        try (java.sql.Statement statement = connection.createStatement();
                             java.sql.ResultSet resultSet = statement.executeQuery(
                                     "SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES "
                                             + "WHERE TABLE_SCHEMA = 'PUBLIC' AND TABLE_TYPE = 'BASE TABLE' "
                                             + "ORDER BY TABLE_NAME")) {
                            List<String> names = new ArrayList<>();
                            while (resultSet.next()) {
                                names.add(resultSet.getString(1));
                            }
                            return names;
                        } catch (java.sql.SQLException e) {
                            throw new IllegalStateException(e.getMessage(), e);
                        }
                    });
        } catch (Exception e) {
            throw new NopException(ERR_DB_MIGRATION_SCHEMA_META_LOOKUP_FAILED)
                    .param(ARG_DETAIL, "the projection builder could not enumerate the tables ("
                            + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()) + ")");
        }
    }
}
