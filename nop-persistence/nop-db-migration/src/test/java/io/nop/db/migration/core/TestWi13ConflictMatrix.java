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
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_BASELINE_NOT_APPLICABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE;
import static io.nop.db.migration.core.MigrationProblemCode.CHECKSUM_MISMATCH;
import static io.nop.db.migration.core.MigrationProblemCode.OUT_OF_ORDER;
import static io.nop.db.migration.core.RepairOption.Kind.ALIGN_CHECKSUM;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Phase 7 conflict-matrix summary (plan Phase 7, second {@code Proof} item): every named
 * conflict row is executed here, not only cited from an earlier phase's test.
 *
 * <ul>
 *   <li>fake × baseline: a fake target at or below the effective baseline is a typed
 *       rejection with zero writes;</li>
 *   <li>fake × checksum: a changed file after a fake row is an explicit
 *       {@code CHECKSUM_MISMATCH}, repair aligns it and the fake marker stays;</li>
 *   <li>baseline × applied-below: raising the baseline above an applied migration is a typed
 *       rejection with zero writes;</li>
 *   <li>out-of-order × baseline: a below-baseline pending migration is suppressed, never
 *       reported as out of order and never seeded;</li>
 *   <li>out-of-order × repeatable: a repeatable migration is never an out-of-order candidate
 *       and still executes;</li>
 *   <li>validate × unknown token: an unknown ledger token is a typed failure for validate
 *       and info, never one of the twelve states.</li>
 * </ul>
 */
class TestWi13ConflictMatrix extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String V1 = "V1.0.0__create_user";
    private static final String V2 = "V2.0.0__create_order";
    private static final String V3 = "V3.0.0__create_item";
    private static final String R1 = "R__view";

    private MigrationEngine engine;
    private MigrationLedgerStore store;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
    }

    @Test
    void testFakeTimesBaselineIsATypedRejectionWithZeroWrites() {
        bootstrapLedger();
        DbMigrationModel v1 = migration(V1, createTable("c1", "matrix_a"));
        DbMigrationModel v2 = migration(V2, createTable("c2", "matrix_b"));
        engine.baseline(V2, false, contextOf(v1, v2));
        String ledger = ledgerFingerprint();

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(fakeApply(V1, v1, v2)));

        assertEquals(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(DbMigrationErrors.ARG_DETAIL))
                .contains("baseline"), error.getMessage());
        assertEquals(ledger, ledgerFingerprint(), "a rejected fake writes nothing");
    }

    @Test
    void testFakeTimesChecksumIsExplicitAndRepairable() {
        DbMigrationModel v1 = migration(V1, createTable("c1", "matrix_c"));
        engine.migrate(fakeApply(V1, v1));
        assertEquals(Boolean.TRUE, store.loadHistory(V1).getFake());

        // the file changed after the fake row was written
        DbMigrationModel changed = migration(V1, createTable("c1", "matrix_c"),
                createTable("c1b", "matrix_c_extra"));
        MigrationValidationResult drift = engine.validate(contextOf(changed));
        assertEquals(List.of(CHECKSUM_MISMATCH), codesOf(drift, V1),
                "a fake row carries a checksum and is compared like an applied row");
        assertEquals(MigrationProblem.Severity.ERROR,
                drift.getProblems(CHECKSUM_MISMATCH).get(0).getSeverity());

        engine.repair(MigrationRepairRequest.of(ALIGN_CHECKSUM, V1).withConfirmation(),
                contextOf(changed));

        assertTrue(engine.validate(contextOf(changed)).isClean(), "the advertised repair fixes it");
        assertEquals(Boolean.TRUE, store.loadHistory(V1).getFake(),
                "the repair aligns the checksum and keeps the fake marker");
    }

    @Test
    void testBaselineTimesAppliedBelowIsATypedRejectionWithZeroWrites() {
        bootstrapLedger();
        DbMigrationModel v2 = migration(V2, createTable("c2", "matrix_d"));
        DbMigrationModel v3 = migration(V3, createTable("c3", "matrix_e"));
        engine.migrate(contextOf(v2));

        NopException error = assertThrows(NopException.class,
                () -> engine.baseline(V3, true, contextOf(v2, v3)));

        assertEquals(ERR_DB_MIGRATION_BASELINE_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(DbMigrationErrors.ARG_DETAIL))
                .contains(V2), error.getMessage());
        assertNull(store.loadHistory(V3), "the rejected baseline writes no row");
    }

    @Test
    void testOutOfOrderTimesBaselineIsSuppressedNotReported() {
        DbMigrationModel v1 = migration(V1, createTable("c1", "matrix_f"));
        DbMigrationModel v2 = migration(V2, createTable("c2", "matrix_g"));
        engine.baseline(V2, false, contextOf(v1, v2));

        MigrationValidationResult validation = engine.validate(contextOf(v1, v2));
        assertTrue(validation.getProblems(OUT_OF_ORDER).isEmpty(),
                "below the baseline is taken over, not out of order: " + validation.toText());

        MigrationResult result = engine.migrate(contextOf(v1, v2));
        assertEquals(0, result.getExecutedCount());
        assertEquals(List.of(V1), result.getBaselineSkippedVersions());
        assertNull(store.loadHistory(V1), "the suppressed migration is never seeded");
    }

    @Test
    void testOutOfOrderTimesRepeatableIsNotACandidateAndExecutes() {
        DbMigrationModel v2 = migration(V2, createTable("c2", "matrix_h"));
        DbMigrationModel r1 = migration(R1, createTable("r1", "matrix_i"));
        engine.migrate(contextOf(v2));

        MigrationValidationResult validation = engine.validate(contextOf(v2, r1));
        assertTrue(validation.getProblems(OUT_OF_ORDER).isEmpty(),
                "a repeatable migration always reruns: it is no out-of-order candidate");

        MigrationResult result = engine.migrate(contextOf(v2, r1));
        assertEquals(1, result.getExecutedCount());
        assertTrue(tableExists("matrix_i"));
    }

    @Test
    void testValidateTimesUnknownTokenIsATypedFailure() {
        bootstrapLedger();
        executeSql("INSERT INTO nop_db_migration_history (version, state) "
                + "VALUES ('V9.0.0__bogus', 'BOGUS')");

        NopException validateError = assertThrows(NopException.class,
                () -> engine.validate(contextOf()));
        assertEquals(ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE.getErrorCode(),
                validateError.getErrorCode());

        NopException infoError = assertThrows(NopException.class, () -> engine.info(contextOf()));
        assertEquals(ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE.getErrorCode(),
                infoError.getErrorCode(), "info never maps an unknown token to a display state");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationContext fakeApply(String version, DbMigrationModel... migrations) {
        MigrationContext context = contextOf(migrations);
        context.setFake(true);
        context.setFakeVersion(version);
        return context;
    }

    private MigrationContext contextOf(DbMigrationModel... migrations) {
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

    private DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
        return migration;
    }

    private CreateTableChange createTable(String id, String tableName) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(new ArrayList<>(List.of(column)));
        return change;
    }

    private static List<MigrationProblemCode> codesOf(MigrationValidationResult result, String version) {
        List<MigrationProblemCode> codes = new ArrayList<>();
        for (MigrationProblem problem : result.getProblems()) {
            if (version == null ? problem.getVersion() == null : version.equals(problem.getVersion())) {
                codes.add(problem.getCode());
            }
        }
        return codes;
    }

    private String ledgerFingerprint() {
        StringBuilder text = new StringBuilder();
        for (NopDbMigrationHistory row : store.loadAllHistory()) {
            text.append(row.getVersion()).append('|').append(row.getState()).append('|')
                    .append(row.getAttempt()).append('|').append(row.getApplyAttempt()).append('|')
                    .append(row.getFake()).append('|').append(row.getBaseline()).append('|')
                    .append(row.getChecksum()).append('\n');
        }
        return text.toString();
    }
}
