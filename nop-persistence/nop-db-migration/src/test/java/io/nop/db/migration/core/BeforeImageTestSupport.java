/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.OrmTestSupport;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.IBeforeImageProvider;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DeleteDataChange;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.InsertColumnModel;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.UpdateColumnModel;
import io.nop.db.migration.model.UpdateDataChange;
import io.nop.orm.IOrmTemplate;
import io.nop.commons.type.StdSqlType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Shared fixture of the before-image tests: a real ORM runtime over the same H2 JDBC seam,
 * a bootstrapped ledger and small migration model builders.
 */
abstract class BeforeImageTestSupport extends AbstractMigrationTestCase {

    protected static final String QS = "default";
    protected static final String VERSION = "1.0.0";
    protected static final String BIZ_ORM = "/nop/db-migration/test/orm/biz-customer.orm.xml";
    protected static final String BIZ_TABLE = "biz_customer";

    protected OrmTestSupport ormSupport;
    protected IOrmTemplate ormTemplate;
    protected MigrationEngine engine;
    protected MigrationLedgerStore store;

    @Override
    @org.junit.jupiter.api.BeforeEach
    protected void setUp() throws Exception {
        super.setUp();
        ormSupport = OrmTestSupport.create(jdbcTemplate, BIZ_ORM);
        ormTemplate = ormSupport.getOrmTemplate();
        engine = new MigrationEngine();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
        executeSql("CREATE TABLE " + BIZ_TABLE + " (ID BIGINT PRIMARY KEY, NAME VARCHAR(100), "
                + "AMOUNT DECIMAL(18,2), CREATED_AT TIMESTAMP, NOTE VARCHAR(200))");
    }

    @Override
    @org.junit.jupiter.api.AfterEach
    protected void tearDown() throws Exception {
        if (ormSupport != null) {
            ormSupport.close();
        }
        super.tearDown();
    }

    protected MigrationContext newContext(List<DbMigrationModel> migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setMigrations(migrations);
        context.setOrmTemplate(ormTemplate);
        context.setInstalledBy("test");
        // the fixture pre-creates the business table to exercise capture and inverse work
        context.setAllowExisting(true);
        return context;
    }

    protected MigrationCommandSession newSession(MigrationContext context) {
        return new MigrationCommandSession(context, store);
    }

    protected MigrationCommandSession newSession(MigrationContext context, IBeforeImageProvider provider) {
        return new MigrationCommandSession(context, store, provider);
    }

    /**
     * Inserts the RUNNING intent row of one change, exactly like the apply loop does before
     * the capture hook, and returns it.
     */
    protected NopDbMigrationChange insertRunningRow(String version, int attempt, int order,
                                                    DbChangeModel change) {
        MigrationEngine.PreparedChange prepared = engine.prepareChanges(version, Collections.singletonList(change)).get(0);
        NopDbMigrationChange row = engine.newChangeRow(store, version, attempt, attempt,
                LedgerRunKind.APPLY, order, prepared, LedgerStates.RUNNING);
        store.insertChange(row);
        return row;
    }

    /** Runs the capturer exactly as the apply loop hook does. */
    protected NopDbMigrationChange capture(MigrationContext context, MigrationCommandSession session,
                                          NopDbMigrationChange row, DbChangeModel change, int order) {
        return capture(context, session, store, row, change, order);
    }

    protected NopDbMigrationChange capture(MigrationContext context, MigrationCommandSession session,
                                          MigrationLedgerStore targetStore, NopDbMigrationChange row,
                                          DbChangeModel change, int order) {
        new BeforeImageCapturer(context, session, engine.getHandlerRegistry())
                .captureAndStore(targetStore, row, change, row.getVersion(), order);
        return store.loadBeforeImageHeader(row.getVersion(), row.getAttempt(), row.getChangeId());
    }

    protected NopDbMigrationChange capture(MigrationContext context, NopDbMigrationChange row,
                                          DbChangeModel change, int order) {
        return capture(context, newSession(context), row, change, order);
    }

    /**
     * Inserts a bare change row (no model change) so the before-image read/write entries can
     * be exercised on their own.
     */
    protected NopDbMigrationChange insertChangeRow(String version, int attempt, String changeId,
                                                   String changeType, String state) {
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(version);
        row.setAttempt(attempt);
        row.setChangeId(changeId);
        row.setRunKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(attempt);
        row.setChangeOrder(0);
        row.setChangeType(changeType);
        row.setState(state);
        row.setInstalledOn(java.time.LocalDateTime.now());
        store.insertChange(row);
        return row;
    }

    protected static io.nop.db.migration.api.BeforeImageDocument sampleDocument(String changeId) {
        io.nop.db.migration.api.BeforeImageData data = new io.nop.db.migration.api.BeforeImageData(
                BIZ_TABLE, "io.nop.db.migration.test.BizCustomer",
                java.util.List.of(
                        new io.nop.db.migration.api.BeforeImageColumn("id", "ID", StdSqlType.BIGINT),
                        new io.nop.db.migration.api.BeforeImageColumn("name", "NAME", StdSqlType.VARCHAR)),
                java.util.List.of("ID"),
                java.util.List.of(java.util.List.of(
                        new io.nop.db.migration.api.BeforeImageValue(StdSqlType.BIGINT, "1"),
                        new io.nop.db.migration.api.BeforeImageValue(StdSqlType.VARCHAR, "Alice"))),
                1);
        return io.nop.db.migration.api.BeforeImageDocument.newBuilder(
                        BeforeImageDocumentCodec.FORMAT_VERSION, VERSION, 1, changeId, "updateData")
                .aspect(io.nop.db.migration.api.BeforeImageAspect.captured("table.columns", "ID,NAME"))
                .aspect(io.nop.db.migration.api.BeforeImageAspect.unavailable("column:NAME:nullable",
                        "not exposed by IDataFieldMeta", BeforeImageCapturer.SOURCE_SCHEMA_META))
                .data(data)
                .build();
    }

    protected String loadContent(NopDbMigrationChange header) {
        return store.loadBeforeImageContent(header.getVersion(), header.getAttempt(), header.getChangeId());
    }

    // ------------------------------------------------------------------
    // model builders
    // ------------------------------------------------------------------

    protected static DbMigrationModel migration(String version, List<DbChangeModel> changes) {
        return migration(version, changes, null);
    }

    protected static DbMigrationModel migration(String version, List<DbChangeModel> changes,
                                                List<DbChangeModel> rollback) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("before-image fixture");
        migration.setChangeset(changes);
        if (rollback != null) {
            io.nop.db.migration.model.RollbackDefinition definition =
                    new io.nop.db.migration.model.RollbackDefinition();
            definition.setChanges(rollback);
            migration.setRollback(definition);
        }
        return migration;
    }

    protected static List<DbChangeModel> changes(DbChangeModel... changes) {
        return new ArrayList<>(Arrays.asList(changes));
    }

    protected static DropColumnChange dropColumn(String id, String table, String column) {
        DropColumnChange change = new DropColumnChange();
        change.setId(id);
        change.setType("dropColumn");
        change.setTableName(table);
        change.setColumnName(column);
        return change;
    }

    protected static AddColumnChange addColumn(String id, String table, String column) {
        AddColumnChange change = new AddColumnChange();
        change.setId(id);
        change.setType("addColumn");
        change.setTableName(table);
        ColumnDefinition definition = new ColumnDefinition();
        definition.setName(column);
        definition.setType(StdSqlType.INTEGER);
        change.setColumns(Collections.singletonList(definition));
        return change;
    }

    protected static AlterColumnChange alterColumnType(String id, String table, String column,
                                                       StdSqlType newType) {
        AlterColumnChange change = new AlterColumnChange();
        change.setId(id);
        change.setType("alterColumn");
        change.setTableName(table);
        change.setColumnName(column);
        change.setNewType(newType);
        return change;
    }

    protected static InsertDataChange insertData(String id, String table, Object... namesAndValues) {
        InsertDataChange change = new InsertDataChange();
        change.setId(id);
        change.setType("insertData");
        change.setTableName(table);
        List<InsertColumnModel> columns = new ArrayList<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            InsertColumnModel column = new InsertColumnModel();
            column.setName((String) namesAndValues[i]);
            setTypedValue(column, namesAndValues[i + 1]);
            columns.add(column);
        }
        change.setColumns(columns);
        return change;
    }

    protected static UpdateDataChange updateData(String id, String table, String where,
                                                 Object... namesAndValues) {
        UpdateDataChange change = new UpdateDataChange();
        change.setId(id);
        change.setType("updateData");
        change.setTableName(table);
        change.setWhere(where);
        List<UpdateColumnModel> columns = new ArrayList<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            UpdateColumnModel column = new UpdateColumnModel();
            column.setName((String) namesAndValues[i]);
            Object value = namesAndValues[i + 1];
            if (value instanceof Number) {
                column.setValueNumeric((Number) value);
            } else if (value instanceof Boolean) {
                column.setValueBoolean((Boolean) value);
            } else if (value instanceof java.time.LocalDate) {
                column.setValueDate((java.time.LocalDate) value);
            } else {
                column.setValue((String) value);
            }
            columns.add(column);
        }
        change.setColumns(columns);
        return change;
    }

    protected static DeleteDataChange deleteData(String id, String table, String where) {
        DeleteDataChange change = new DeleteDataChange();
        change.setId(id);
        change.setType("deleteData");
        change.setTableName(table);
        change.setWhere(where);
        return change;
    }

    private static void setTypedValue(InsertColumnModel column, Object value) {
        if (value instanceof Number) {
            column.setValueNumeric((Number) value);
        } else if (value instanceof Boolean) {
            column.setValueBoolean((Boolean) value);
        } else if (value instanceof java.time.LocalDate) {
            column.setValueDate((java.time.LocalDate) value);
        } else {
            column.setValue((String) value);
        }
    }

    protected void insertCustomer(long id, String name, String amount, String createdAt, String note) {
        jdbcTemplate.executeUpdate(io.nop.core.lang.sql.SQL.begin()
                .sql("INSERT INTO " + BIZ_TABLE + " (ID, NAME, AMOUNT, CREATED_AT, NOTE) VALUES (")
                .param(id).sql(",").param(name).sql(",").param(new java.math.BigDecimal(amount)).sql(",")
                .param(java.time.LocalDateTime.parse(createdAt)).sql(",").param(note).sql(")").end());
    }

    protected int countCustomers() {
        return jdbcTemplate.findLong(io.nop.core.lang.sql.SQL.begin()
                .sql("SELECT COUNT(*) FROM " + BIZ_TABLE).end(), 0L).intValue();
    }

    /**
     * A delegating {@link io.nop.dao.jdbc.IJdbcTemplate} that records every SQL text, so a
     * test can prove which statements a component does (and does not) execute.
     */
    protected io.nop.dao.jdbc.IJdbcTemplate recordingTemplate(List<String> sqlTexts) {
        return (io.nop.dao.jdbc.IJdbcTemplate) java.lang.reflect.Proxy.newProxyInstance(
                io.nop.dao.jdbc.IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{io.nop.dao.jdbc.IJdbcTemplate.class},
                (proxy, method, args) -> {
                    if (args != null && args.length > 0
                            && args[0] instanceof io.nop.core.lang.sql.SQL
                            && ("executeQuery".equals(method.getName())
                            || "executeUpdate".equals(method.getName())
                            || "exists".equals(method.getName()))) {
                        sqlTexts.add(((io.nop.core.lang.sql.SQL) args[0]).getText());
                    }
                    try {
                        return method.invoke(jdbcTemplate, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    protected static BeforeImageRequirement requirement(String name) {
        return BeforeImageRequirement.valueOf(name);
    }
}
