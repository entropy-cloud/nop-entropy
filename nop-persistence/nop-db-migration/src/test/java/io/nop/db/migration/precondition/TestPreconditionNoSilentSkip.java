/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.PreconditionOnFail;
import io.nop.db.migration.core.MigrationCommandSession;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationHistoryManager;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.AndPrecondition;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DbPreconditionModel;
import io.nop.db.migration.model.EqlCheckPrecondition;
import io.nop.db.migration.model.TableExistsPrecondition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_INCONSISTENT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI12 Phase 5: the "no silent skip" architecture contract of the precondition
 * surface. Every unavailable path is a typed failure, never a {@code continue}, an
 * empty catch, a null answer or a boolean placeholder:
 *
 * <ul>
 *   <li>an unregistered checker / unknown model class fails typed;</li>
 *   <li>an empty container fails typed;</li>
 *   <li>an unknown ledger state fails typed instead of meaning "not applied";</li>
 *   <li>{@code eqlCheck} without an ORM runtime fails typed (no raw SQL fallback);</li>
 *   <li>the source scan proves there is no silent-skip branch in the package.</li>
 * </ul>
 */
class TestPreconditionNoSilentSkip extends AbstractMigrationTestCase {

    private static final Pattern EMPTY_CATCH = Pattern.compile("catch\\s*\\([^)]*\\)\\s*\\{\\s*}");

    private MigrationEngine engine;

    @BeforeEach
    void setUpEngine() {
        engine = new MigrationEngine();
    }

    @Test
    void testUnregisteredCheckerIsATypedErrorNeverASkip() {
        MigrationEngine noCheckers = new MigrationEngine() {
            @Override
            protected void registerDefaultPreconditionCheckers() {
                // the model type is known, the checker is not registered
            }
        };
        DbMigrationModel migration = createTableMigration("1.0.0", "silent_unknown_t");
        migration.setPreconditions(List.of(tableExists("silent-leaf", "silent_source_t")));

        NopException e = assertThrows(NopException.class,
            () -> noCheckers.migrate(context(List.of(migration))));
        assertEquals(ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE.getErrorCode(), e.getErrorCode());
        assertEquals("silent-leaf", e.getParam(ARG_PRECONDITION_ID));
        assertEquals("tableExists", e.getParam(ARG_PRECONDITION_TYPE));

        assertFalse(tableExists("silent_unknown_t"));
        assertNull(history("1.0.0"), "the rejection is before the seed row");
        assertTrue(ledgerStore().loadAllChanges().isEmpty());
    }

    @Test
    void testUnknownModelClassIsATypedError() {
        DbMigrationModel migration = createTableMigration("1.0.0", "silent_class_t");
        UnknownPrecondition unknown = new UnknownPrecondition();
        unknown.setId("unknown-class-leaf");
        migration.setPreconditions(List.of(unknown));

        NopException e = assertThrows(NopException.class,
            () -> engine.migrate(context(List.of(migration))));
        assertEquals(ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE.getErrorCode(), e.getErrorCode());
        assertEquals("unknown-class-leaf", e.getParam(ARG_PRECONDITION_ID));
        assertEquals("1.0.0", e.getParam(ARG_VERSION));

        assertNull(history("1.0.0"));
        assertTrue(ledgerStore().loadAllChanges().isEmpty());
    }

    @Test
    void testEmptyContainerIsATypedError() {
        AndPrecondition empty = new AndPrecondition();
        empty.setId("empty-container");
        empty.setPreconditions(List.of());

        DbMigrationModel migration = createTableMigration("1.0.0", "silent_empty_t");
        migration.setPreconditions(List.of(empty));

        NopException e = assertThrows(NopException.class,
            () -> engine.migrate(context(List.of(migration))));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals("empty-container", e.getParam(ARG_PRECONDITION_ID));

        assertFalse(tableExists("silent_empty_t"));
        assertNull(history("1.0.0"));
    }

    @Test
    void testUnknownHistoryStateIsATypedErrorNeverNotApplied() {
        seedHistory("1.0.0", "MYSTERY");
        DbMigrationModel migration = createTableMigration("1.0.0", "silent_state_t");

        NopException e = assertThrows(NopException.class,
            () -> engine.migrate(context(List.of(migration))));
        // the command path classifies every history row before filtering residues
        assertEquals(ERR_DB_MIGRATION_LEDGER_INCONSISTENT.getErrorCode(), e.getErrorCode());
        assertEquals("MYSTERY", e.getParam(ARG_STATE));

        // the read-only applied view is the other surface: the state machine rejects the token
        // instead of interpreting it as "not applied"
        MigrationCommandSession session = new MigrationCommandSession(
            context(List.of(migration)), ledgerStore());
        NopException viewError = assertThrows(NopException.class, () -> session.isApplied("1.0.0"));
        assertEquals(ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE.getErrorCode(), viewError.getErrorCode());

        assertFalse(tableExists("silent_state_t"));
        assertEquals("MYSTERY", history("1.0.0").getState(), "the unknown token is never rewritten");
        assertTrue(ledgerStore().loadAllChanges().isEmpty());
    }

    @Test
    void testEqlCheckWithoutOrmIsATypedErrorAndTheChangesetNeverRuns() {
        EqlCheckPrecondition eql = new EqlCheckPrecondition();
        eql.setId("eql-no-orm");
        eql.setBody("select o.id from TestV2 o");

        DbMigrationModel migration = createTableMigration("1.0.0", "silent_eql_t");
        migration.setPreconditions(List.of(eql));

        NopException e = assertThrows(NopException.class,
            () -> engine.migrate(context(List.of(migration))));
        assertEquals(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(), e.getErrorCode());

        assertFalse(tableExists("silent_eql_t"));
        assertTrue(ledgerStore().loadAllChanges().isEmpty());
    }

    @Test
    void testPreconditionSourcesHaveNoSilentSkipBranch() throws IOException {
        for (Path file : preconditionSources()) {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            assertFalse(text.contains("continue;"),
                "no silent-skip branch in the precondition package: " + file);
            assertFalse(EMPTY_CATCH.matcher(text).find(), "empty catch block in " + file);
            assertFalse(text.contains("// TODO") || text.contains("// FIXME"),
                "no TODO/FIXME is a finished implementation: " + file);
            if (implementsChecker(text)) {
                assertFalse(Pattern.compile("return\\s+null\\s*;").matcher(text).find(),
                    "a checker never returns null as its answer: " + file);
            }
        }

        String evaluator = Files.readString(
            moduleRoot().resolve("src/main/java/io/nop/db/migration/precondition/PreconditionEvaluator.java"),
            StandardCharsets.UTF_8);
        assertTrue(evaluator.contains("if (checker == null)"),
            "the unknown-checker branch is explicit");
        assertTrue(evaluator.contains("if (result == null)"),
            "a null checker result is a typed error, not satisfied");
    }

    @Test
    void testEngineHasNoClassKeyedPreconditionLookup() throws IOException {
        String engine = Files.readString(
            moduleRoot().resolve("src/main/java/io/nop/db/migration/core/MigrationEngine.java"),
            StandardCharsets.UTF_8);
        assertFalse(engine.contains("preconditionCheckers.get("),
            "dispatch goes through the evaluator's type table, never a Class lookup");
        assertTrue(engine.contains("registerPreconditionChecker(String type"),
            "the canonical registration entry takes the type token");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static boolean implementsChecker(String source) {
        return source.contains("implements IPreconditionChecker");
    }

    private MigrationContext context(List<DbMigrationModel> migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(migrations);
        return context;
    }

    private MigrationLedgerStore ledgerStore() {
        return new MigrationHistoryManager(jdbcTemplate, "default").getLedgerStore();
    }

    private NopDbMigrationHistory history(String version) {
        return ledgerStore().loadHistory(version);
    }

    private void seedHistory(String version, String state) {
        new MigrationHistoryManager(jdbcTemplate, "default").ensureHistoryTableExists(dialect);
        NopDbMigrationHistory row = ledgerStore().getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(state);
        row.setAttempt(1);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(1);
        row.setDescription("constructed " + version);
        row.setType("VERSIONED");
        row.setChecksum("seed-checksum");
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        ledgerStore().insertHistoryIfAbsent(row);
        assertNotNull(history(version));
    }

    private static TableExistsPrecondition tableExists(String id, String tableName) {
        TableExistsPrecondition node = new TableExistsPrecondition();
        node.setId(id);
        node.setTableName(tableName);
        return node;
    }

    private static DbMigrationModel createTableMigration(String version, String tableName) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("create " + tableName);

        CreateTableChange change = new CreateTableChange();
        change.setId("create-" + tableName);
        change.setType("createTable");
        change.setName(tableName);

        ColumnDefinition idColumn = new ColumnDefinition();
        idColumn.setName("id");
        idColumn.setType(StdSqlType.VARCHAR);
        idColumn.setSize(36);
        idColumn.setPrimaryKey(true);
        idColumn.setNullable(false);
        change.setColumns(Collections.singletonList(idColumn));

        migration.setChangeset(Collections.singletonList(change));
        return migration;
    }

    private Path moduleRoot() {
        Path dir = Paths.get("").toAbsolutePath().normalize();
        while (dir != null) {
            Path nested = dir.resolve(Paths.get("nop-persistence", "nop-db-migration"));
            if (Files.isDirectory(nested.resolve("src/main/java"))) {
                return nested;
            }
            if (Files.isDirectory(dir.resolve("src/main/java"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("cannot locate the nop-db-migration module root");
    }

    private List<Path> preconditionSources() throws IOException {
        Path root = moduleRoot().resolve("src/main/java/io/nop/db/migration/precondition");
        List<Path> files = new ArrayList<>();
        try (java.util.stream.Stream<Path> stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(".java"))
                .sorted()
                .forEach(files::add);
        }
        assertFalse(files.isEmpty());
        return files;
    }

    /**
     * A precondition model that the single type table does not know: it must always be a
     * typed failure, never skipped.
     */
    static class UnknownPrecondition extends DbPreconditionModel {
        private String id;
        private String type;
        private PreconditionOnFail onFail;

        @Override
        public String getId() {
            return id;
        }

        @Override
        public void setId(String id) {
            this.id = id;
        }

        @Override
        public String getType() {
            return type;
        }

        @Override
        public void setType(String type) {
            this.type = type;
        }

        @Override
        public PreconditionOnFail getOnFail() {
            return onFail;
        }

        @Override
        public void setOnFail(PreconditionOnFail onFail) {
            this.onFail = onFail;
        }
    }
}
