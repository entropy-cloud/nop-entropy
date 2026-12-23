/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.dao.dialect.IDialect;
import io.nop.dataset.IDataFieldMeta;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.api.IMigrationRenderer;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHANGE_TYPE_REQUIRED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase-1 engine integration: the three native types end to end, the
 * renameColumn live-defect fix, render-once and the probe wiring.
 */
class TestMigrationEnginePhase1 extends AbstractMigrationTestCase {

    @Test
    void testThreeNativeTypesEndToEndThroughTheNewSeam() {
        MigrationEngine engine = new MigrationEngine();
        DbMigrationModel migration = migration("1.0.0",
                createTable("p1-create", "phase1_t"),
                addColumn("p1-add", "phase1_t", "email"),
                renameTable("p1-rename", "phase1_t", "phase1_renamed"));

        MigrationResult result = engine.migrate(newContext(migration));

        assertEquals(1, result.getRecords().size());
        assertTrue(result.getRecords().get(0).isSuccess(),
                String.valueOf(result.getRecords().get(0).getErrorMessage()));
        MigrationHistoryManager history = new MigrationHistoryManager(jdbcTemplate, "default");
        assertEquals(LedgerStates.SUCCEEDED, history.getMigrationByVersion("1.0.0").getState());
        assertTrue(tableExists("phase1_renamed"), "renameTable must go through DdlSqlCreator on H2");
        assertTrue(columnNames("phase1_renamed").contains("email"), "addColumn must have executed");
    }

    @Test
    void testRenameColumnIsExecutableThroughTheEngine() {
        // live defect: the programmatic engine never registered renameColumn,
        // so it failed with UNKNOWN_CHANGE_TYPE even though IoC configured it
        executeSql("CREATE TABLE rc_t (id INT PRIMARY KEY, old_col VARCHAR(20))");
        MigrationEngine engine = new MigrationEngine();

        engine.migrate(newContext(migration("1.0.0", renameColumn("rc-1", "rc_t", "old_col", "new_col"))));

        MigrationHistoryManager history = new MigrationHistoryManager(jdbcTemplate, "default");
        assertEquals(LedgerStates.SUCCEEDED, history.getMigrationByVersion("1.0.0").getState());
        List<String> columns = columnNames("rc_t");
        assertTrue(columns.contains("new_col"), columns.toString());
        assertFalse(columns.contains("old_col"), columns.toString());
    }

    @Test
    void testNullChangeTypeIsTypedInsteadOfSilentlyReturning() {
        MigrationEngine engine = new MigrationEngine();
        CreateTableChange change = createTable("null-type", "t_null_type");
        change.setType(null);

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(newContext(migration("1.0.0", change))));

        assertEquals(ERR_DB_MIGRATION_CHANGE_TYPE_REQUIRED.getErrorCode(), error.getErrorCode());
    }

    @Test
    void testBlankRequiredFieldIsTypedInsteadOfSilentlySkipping() {
        MigrationEngine engine = new MigrationEngine();
        CreateTableChange change = createTable("blank-name", null);

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(newContext(migration("1.0.0", change))));

        assertEquals(ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED.getErrorCode(), error.getErrorCode());
    }

    @Test
    void testProbeHandlerIsInvokedAtRuntime() {
        MigrationEngine engine = new MigrationEngine();
        int[] probeCount = {0};
        engine.registerExecutor("probeType", (change, context, dialect) -> probeCount[0]++);
        CreateTableChange probe = createTable("probe-1", "probe_t");
        probe.setType("probeType");

        engine.migrate(newContext(migration("1.0.0", probe)));

        assertEquals(1, probeCount[0],
                "the probe must be called by the engine at runtime, not merely registered");
    }

    @Test
    void testEachChangeIsRenderedExactlyOnce() {
        RecordingEngine engine = new RecordingEngine();

        engine.migrate(newContext(migration("1.0.0",
                createTable("ro-1", "t_ro"),
                addColumn("ro-2", "t_ro", "email"))));

        assertEquals(Map.of("ro-1", 1, "ro-2", 1), engine.recording.renders,
                "the renderer is called exactly once per change");
    }

    private MigrationContext newContext(DbMigrationModel migration) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setInstalledBy("test-user");
        // the fixture pre-creates the target table to exercise the change itself
        context.setAllowExisting(true);
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(List.of(migration)));
        return context;
    }

    private List<String> columnNames(String tableName) {
        List<String> names = new ArrayList<>();
        for (IDataFieldMeta field : jdbcTemplate.getTableMeta("default", tableName).getFieldMetas()) {
            names.add(field.getFieldName().toLowerCase());
        }
        return names;
    }

    private static DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("phase1 " + version);
        migration.setChangeset(new ArrayList<>(List.of(changes)));
        return migration;
    }

    private static CreateTableChange createTable(String id, String tableName) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.VARCHAR);
        column.setSize(36);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(List.of(column));
        return change;
    }

    private static AddColumnChange addColumn(String id, String tableName, String columnName) {
        AddColumnChange change = new AddColumnChange();
        change.setId(id);
        change.setType("addColumn");
        change.setTableName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName(columnName);
        column.setType(StdSqlType.VARCHAR);
        column.setSize(100);
        column.setNullable(true);
        change.setColumns(List.of(column));
        return change;
    }

    private static RenameTableChange renameTable(String id, String oldName, String newName) {
        RenameTableChange change = new RenameTableChange();
        change.setId(id);
        change.setType("renameTable");
        change.setOldTableName(oldName);
        change.setNewTableName(newName);
        return change;
    }

    private static RenameColumnChange renameColumn(String id, String tableName,
                                                   String columnName, String newColumnName) {
        RenameColumnChange change = new RenameColumnChange();
        change.setId(id);
        change.setType("renameColumn");
        change.setTableName(tableName);
        change.setColumnName(columnName);
        change.setNewColumnName(newColumnName);
        return change;
    }

    /**
     * A recording renderer around the real one, injected through the engine's
     * renderer factory.
     */
    static final class RecordingRenderer implements IMigrationRenderer {
        private final IMigrationRenderer delegate;
        private final Map<String, Integer> renders = new LinkedHashMap<>();

        RecordingRenderer(IMigrationRenderer delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<MigrationStatement> render(DbChangeModel change, String version, int changeOrder) {
            renders.merge(change.getId(), 1, Integer::sum);
            return delegate.render(change, version, changeOrder);
        }
    }

    static final class RecordingEngine extends MigrationEngine {
        private RecordingRenderer recording;

        @Override
        protected IMigrationRenderer newRenderer(MigrationContext context, IDialect dialect) {
            recording = new RecordingRenderer(new MigrationRenderer(getHandlerRegistry(), context, dialect));
            return recording;
        }
    }
}
