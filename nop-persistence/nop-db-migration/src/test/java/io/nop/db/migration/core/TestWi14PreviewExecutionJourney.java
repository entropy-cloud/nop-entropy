/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.type.StdSqlType;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.api.DdlStatement;
import io.nop.db.migration.api.DmlStatement;
import io.nop.db.migration.api.EqlStatement;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.api.IMigrationRenderer;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.InsertColumnModel;
import io.nop.db.migration.model.InsertDataChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * WI14 Phase 5 end-to-end journey (plan item "Scenario A" sharpened): on one and the same
 * initial database, the ordered statements of {@code plan --sql}, {@code migrate
 * --dry-run --sql} and the real {@code migrate} execution are element-wise identical
 * inside the equivalence domain (kind / sql / params / order / version identity), and the
 * ledger state after the real run matches the preview's verdicts. D12's two-sided test
 * ({@link TestMigrationDryRun#testInDomainStatementsEqualTheRealExecution}) compares the
 * dry-run against the execution; this journey adds the read-only {@code plan} as the
 * third corner so the three commands share one provable statement stream.
 */
class TestWi14PreviewExecutionJourney extends AbstractMigrationTestCase {

    private static final String QS = "default";

    private MigrationLedgerStore store;
    private JourneyEngine engine;

    /** Engine that records the statements the real execution renders at its seam. */
    static final class JourneyEngine extends MigrationEngine {
        final List<List<MigrationStatement>> renderedDuringRealRun = new ArrayList<>();
        boolean inExecution;

        @Override
        protected IMigrationRenderer newRenderer(MigrationContext context,
                                                 io.nop.dao.dialect.IDialect dialect) {
            IMigrationRenderer target = super.newRenderer(context, dialect);
            return (change, version, changeOrder) -> {
                List<MigrationStatement> statements = target.render(change, version, changeOrder);
                if (inExecution) {
                    renderedDuringRealRun.add(statements);                }
                return statements;
            };
        }

        @Override
        protected void executeChange(io.nop.db.migration.model.DbChangeModel change,
                                     MigrationContext context, IMigrationRenderer renderer,
                                     String version, int changeOrder) {
            inExecution = true;
            try {
                super.executeChange(change, context, renderer, version, changeOrder);
            } finally {
                inExecution = false;
            }
        }
    }

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new JourneyEngine();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
    }

    @Test
    void testPlanDryRunAndRealExecutionProduceTheSameInDomainStatementStream() throws Exception {
        DbMigrationModel applied = createTableMigration("V0.1.0__base", "t_base");
        DbMigrationModel pendingCreate = createTableMigration("V1.0.0__create", "t_journey");
        DbMigrationModel pendingInsert = insertMigration("V2.0.0__insert", "t_journey");

        bootstrapLedger();
        seedApplied(applied);

        // 1. plan --sql: the read-only candidate stream
        MigrationContext planContext = context(applied, pendingCreate, pendingInsert);
        planContext.setSqlPreview(true);
        MigrationPlanResult plan = engine.plan(planContext);

        // 2. migrate --dry-run --sql: the lock-precise preview on the same untouched ledger
        MigrationContext dryContext = context(applied, pendingCreate, pendingInsert);
        dryContext.setSqlPreview(true);
        MigrationPlanResult dryRun = engine.migrateDryRun(dryContext);

        // 3. the real execution on the still-identical database (both previews are read-only)
        engine.renderedDuringRealRun.clear();
        MigrationContext runContext = context(applied, pendingCreate, pendingInsert);
        engine.migrate(runContext);

        List<MigrationPreviewStatement> planStatements = statementsOf(plan);
        List<MigrationPreviewStatement> dryRunStatements = statementsOf(dryRun);
        List<MigrationStatement> executed = executedStatements();

        // the applied migration contributes no statement anywhere
        assertEquals(2, planStatements.size(), "plan renders only the two pending migrations");
        assertEquals(planStatements.size(), dryRunStatements.size());
        assertEquals(planStatements.size(), executed.size());

        for (int i = 0; i < executed.size(); i++) {
            MigrationStatement real = executed.get(i);
            MigrationPreviewStatement fromPlan = planStatements.get(i);
            MigrationPreviewStatement fromDryRun = dryRunStatements.get(i);
            assertEquals(real.getKind(), fromPlan.getKind(), "plan kind at " + i);
            assertEquals(real.getKind(), fromDryRun.getKind(), "dry-run kind at " + i);
            assertEquals(sqlOf(real), fromPlan.getSql(), "plan sql at " + i);
            assertEquals(sqlOf(real), fromDryRun.getSql(), "dry-run sql at " + i);
            assertEquals(paramsOf(real), fromPlan.getParams(), "plan params at " + i);
            assertEquals(paramsOf(real), fromDryRun.getParams(), "dry-run params at " + i);
            String expectedVersion = i == 0 ? "V1.0.0__create" : "V2.0.0__insert";
            assertEquals(expectedVersion, fromPlan.getVersion(), "plan version identity at " + i);
            assertEquals(expectedVersion, fromDryRun.getVersion(), "dry-run version identity at " + i);
        }

        // every entry is in-domain and the preview verdicts match the real outcome
        for (String version : new String[]{"V0.1.0__base", "V1.0.0__create", "V2.0.0__insert"}) {
            MigrationPlanEntry entry = dryRun.getEntry(version);
            assertNotNull(entry, version);
            assertEquals(MigrationEquivalenceDomain.IN, entry.getEquivalenceDomain(),
                    version + " is in the equivalence domain");
            assertNull(entry.getEquivalenceReason());
        }
        assertEquals("APPLIED", dryRun.getEntry("V0.1.0__base").getAction().name());
        assertEquals("EXECUTE", dryRun.getEntry("V1.0.0__create").getAction().name());
        assertEquals("EXECUTE", dryRun.getEntry("V2.0.0__insert").getAction().name());

        // the ledger after the real run agrees with the dry-run's forecast
        assertEquals(LedgerStates.SUCCEEDED, stateOf("V1.0.0__create"));
        assertEquals(LedgerStates.SUCCEEDED, stateOf("V2.0.0__insert"));
        assertEquals(LedgerStates.SUCCEEDED, stateOf("V0.1.0__base"));
    }

    private List<MigrationPreviewStatement> statementsOf(MigrationPlanResult result) {
        List<MigrationPreviewStatement> statements = new ArrayList<>();
        for (MigrationPlanEntry entry : result.getEntries()) {
            for (MigrationChangePlan change : entry.getChanges()) {
                statements.addAll(change.getStatements());
            }
        }
        return statements;
    }

    private List<MigrationStatement> executedStatements() {
        List<MigrationStatement> statements = new ArrayList<>();
        for (List<MigrationStatement> rendered : engine.renderedDuringRealRun) {
            statements.addAll(rendered);
        }
        return statements;
    }

    private String stateOf(String version) {
        NopDbMigrationHistory row = store.loadHistory(version);
        assertNotNull(row, version);
        return row.getState();
    }

    private static String sqlOf(MigrationStatement statement) {
        if (statement instanceof DdlStatement) {
            return ((DdlStatement) statement).getSql();
        }
        if (statement instanceof DmlStatement) {
            return ((DmlStatement) statement).getSql();
        }
        if (statement instanceof EqlStatement) {
            return ((EqlStatement) statement).getSql();
        }
        return ((EscapeHatchStatement) statement).getPayload();
    }

    private static List<Object> paramsOf(MigrationStatement statement) {
        if (statement instanceof DdlStatement) {
            return ((DdlStatement) statement).getParams();
        }
        if (statement instanceof DmlStatement) {
            return ((DmlStatement) statement).getParams();
        }
        if (statement instanceof EqlStatement) {
            return ((EqlStatement) statement).getParams();
        }
        return List.of();
    }

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return context;
    }

    private void bootstrapLedger() {
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
    }

    private void seedApplied(DbMigrationModel migration) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(migration.getVersion());
        row.setState(LedgerStates.SUCCEEDED);
        row.setAttempt(1);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(1);
        row.setChecksum(MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setType("VERSIONED");
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        store.insertHistoryIfAbsent(row);
    }

    private DbMigrationModel createTableMigration(String version, String tableName) {
        CreateTableChange change = new CreateTableChange();
        change.setId("c-" + version);
        change.setType("createTable");
        change.setName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(new ArrayList<>(List.of(column)));
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(List.of(change)));
        return migration;
    }

    private DbMigrationModel insertMigration(String version, String tableName) {
        InsertDataChange change = new InsertDataChange();
        change.setId("c-" + version);
        change.setType("insertData");
        change.setTableName(tableName);
        InsertColumnModel column = new InsertColumnModel();
        column.setName("id");
        column.setValueNumeric(1);
        change.setColumns(List.of(column));
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(List.of(change)));
        return migration;
    }
}
