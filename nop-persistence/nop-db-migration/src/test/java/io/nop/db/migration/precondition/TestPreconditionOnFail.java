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
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.PreconditionOnFail;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationDiagnostic;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationFileScanner;
import io.nop.db.migration.core.MigrationHistoryManager;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.model.AndPrecondition;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DbPreconditionModel;
import io.nop.db.migration.model.NotPrecondition;
import io.nop.db.migration.model.OrPrecondition;
import io.nop.db.migration.model.TableExistsPrecondition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI12 Phase 2: onFail behavior at the engine level - HALT is a command-level stop,
 * CONTINUE / WARN execute with structured diagnostics, unknown types fail before the
 * seed row, one evaluation per attempt, and no silent skip in the source.
 */
class TestPreconditionOnFail extends AbstractMigrationTestCase {

    private static final String E2E_LOCATION = "/nop/db-migration/preconditions-v2/e2e";

    private MigrationEngine engine;

    @BeforeEach
    void setUpEngine() {
        engine = new MigrationEngine();
    }

    // ------------------------------------------------------------------
    // HALT
    // ------------------------------------------------------------------

    @Test
    void testHaltStopsCommandEvenWhenFailFastAndFailOnErrorAreFalse() {
        DbMigrationModel guarded = createTableMigration("1.0.0", "halt_guarded_t");
        guarded.setFailOnError(false);
        guarded.setPreconditions(List.of(tableExists("pre-halt", "halt_missing_t", null)));
        DbMigrationModel following = createTableMigration("1.0.1", "halt_following_t");

        MigrationContext context = context(List.of(guarded, following));
        context.setFailFast(false);

        NopException e = assertThrows(NopException.class, () -> engine.migrate(context));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_FAILED.getErrorCode(), e.getErrorCode());
        assertEquals("pre-halt", e.getParam(ARG_PRECONDITION_ID));
        assertEquals("tableExists", e.getParam(ARG_PRECONDITION_TYPE));
        assertFalse(tableExists("halt_guarded_t"), "the changeset of the failing migration never runs");
        assertFalse(tableExists("halt_following_t"),
            "HALT stops the whole command regardless of fail-fast / failOnError");
    }

    @Test
    void testHaltLeavesTheSeedRowPendingWithoutAttemptOrChangeRows() {
        DbMigrationModel guarded = createTableMigration("1.0.0", "halt_state_t");
        guarded.setPreconditions(List.of(tableExists("pre-state", "state_missing_t", null)));

        assertThrows(NopException.class, () -> engine.migrate(context(List.of(guarded))));

        MigrationLedgerStore store = ledgerStore();
        NopDbMigrationHistory row = store.loadHistory("1.0.0");
        assertNotNull(row, "prepareUnit seeded the PENDING row before the evaluation");
        assertEquals(LedgerStates.PENDING, row.getState(),
            "a new execution keeps PENDING: no FAILED, no attempt");
        assertEquals(0, row.getAttempt());
        assertTrue(store.loadAllChanges().isEmpty(), "no change row is written");
    }

    @Test
    void testHaltOnRepeatableRerunKeepsThePriorSucceededRow() {
        engine.migrate(context(List.of(createTableMigration("R__rep_guard", "rep_guard_t"))));
        NopDbMigrationHistory before = ledgerStore().loadHistory("R__rep_guard");
        assertEquals(LedgerStates.SUCCEEDED, before.getState());

        // changed content forces a re-run, then the precondition blocks it
        DbMigrationModel rerun = createTableMigration("R__rep_guard", "rep_guard_t2");
        rerun.setPreconditions(List.of(tableExists("pre-rep", "rep_missing_t", null)));
        assertThrows(NopException.class, () -> engine.migrate(context(List.of(rerun))));

        NopDbMigrationHistory after = ledgerStore().loadHistory("R__rep_guard");
        assertEquals(LedgerStates.SUCCEEDED, after.getState(), "SUCCEEDED is never overwritten");
        assertEquals(before.getAttempt(), after.getAttempt());
        assertEquals(before.getChecksum(), after.getChecksum());
    }

    // ------------------------------------------------------------------
    // CONTINUE / WARN
    // ------------------------------------------------------------------

    @Test
    void testContinueExecutesAndRecordsInfoDiagnostic() {
        DbMigrationModel migration = createTableMigration("1.0.0", "continue_t");
        migration.setPreconditions(List.of(tableExists("pre-continue", "continue_missing_t",
            PreconditionOnFail.CONTINUE)));

        MigrationResult result = engine.migrate(context(List.of(migration)));

        assertTrue(tableExists("continue_t"), "CONTINUE executes the changeset");
        assertEquals(1, result.getRecords().size());
        assertTrue(result.getRecords().get(0).isSuccess());

        List<MigrationDiagnostic> info = result.getDiagnostics(MigrationDiagnostic.Severity.INFO);
        assertEquals(1, info.size());
        assertEquals("pre-continue", info.get(0).getPreconditionId());
        assertEquals("tableExists", info.get(0).getPreconditionType());
        assertEquals("1.0.0", info.get(0).getVersion());
        assertNotNull(info.get(0).getMessage());
        assertTrue(result.getDiagnostics(MigrationDiagnostic.Severity.WARN).isEmpty());
    }

    @Test
    void testWarnExecutesAndIsDistinguishedBySeverity() {
        DbMigrationModel migration = createTableMigration("1.0.0", "warn_t");
        migration.setPreconditions(List.of(tableExists("pre-warn", "warn_missing_t",
            PreconditionOnFail.WARN)));

        MigrationResult result = engine.migrate(context(List.of(migration)));

        assertTrue(tableExists("warn_t"), "WARN executes the changeset like CONTINUE");
        assertEquals(1, result.getDiagnostics(MigrationDiagnostic.Severity.WARN).size());
        assertTrue(result.getDiagnostics(MigrationDiagnostic.Severity.INFO).isEmpty(),
            "WARN and CONTINUE differ by severity, not by log text");
        MigrationDiagnostic warn = result.getDiagnostics(MigrationDiagnostic.Severity.WARN).get(0);
        assertEquals("pre-warn", warn.getPreconditionId());
        assertEquals("tableExists", warn.getPreconditionType());
    }

    // ------------------------------------------------------------------
    // unknown type: typed error before the seed row (zero ledger write)
    // ------------------------------------------------------------------

    @Test
    void testUnknownCheckerIsRejectedBeforeTheSeedRow() {
        MigrationEngine noCheckers = new MigrationEngine() {
            @Override
            protected void registerDefaultPreconditionCheckers() {
                // intentionally empty: the model type is known but no checker is registered
            }
        };

        DbMigrationModel migration = createTableMigration("1.0.0", "unknown_t");
        migration.setPreconditions(List.of(tableExists("pre-unknown", "unknown_source_t", null)));

        NopException e = assertThrows(NopException.class,
            () -> noCheckers.migrate(context(List.of(migration))));
        assertEquals(ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE.getErrorCode(), e.getErrorCode());
        assertEquals("pre-unknown", e.getParam(ARG_PRECONDITION_ID));
        assertEquals("tableExists", e.getParam(ARG_PRECONDITION_TYPE));
        assertFalse(tableExists("unknown_t"));

        MigrationLedgerStore store = ledgerStore();
        assertNull(store.loadHistory("1.0.0"), "the validation runs before the seed row");
        assertTrue(store.loadAllChanges().isEmpty(), "no change row");
    }

    // ------------------------------------------------------------------
    // wiring: the engine really evaluates the tree, exactly once per attempt
    // ------------------------------------------------------------------

    @Test
    void testEngineEvaluatesTheTreeOncePerAttempt() {
        CountingChecker probe = new CountingChecker();
        MigrationEngine probeEngine = new MigrationEngine() {
            @Override
            protected void registerDefaultPreconditionCheckers() {
            }
        };
        probeEngine.registerPreconditionChecker("tableExists", probe);

        DbMigrationModel migration = createTableMigration("1.0.0", "probe_t");
        migration.setPreconditions(List.of(tableExists("probe-leaf", "probe_source_t", null)));

        MigrationResult result = probeEngine.migrate(context(List.of(migration)));

        assertEquals(1, probe.count,
            "one evaluation per attempt: the duplicate call sites in the unit paths are gone");
        assertEquals(List.of("probe-leaf"), probe.visited);
        assertTrue(tableExists("probe_t"));
        assertEquals(1, result.getRecords().size());
    }

    @Test
    void testProgrammaticModelWithoutDeclaredTypeDispatches() {
        jdbcTemplate.executeUpdate(io.nop.core.lang.sql.SQL.begin()
            .append("CREATE TABLE derived_source_t (id INT)").end());

        DerivedTableExists derived = new DerivedTableExists();
        derived.setId("derived-leaf");
        derived.setTableName("derived_source_t");
        // no setType: the token is derived from the class (superclass chain)

        DbMigrationModel migration = createTableMigration("1.0.0", "derived_t");
        migration.setPreconditions(List.of(derived));

        MigrationResult result = engine.migrate(context(List.of(migration)));
        assertTrue(result.getRecords().get(0).isSuccess());
        assertTrue(tableExists("derived_t"));
    }

    // ------------------------------------------------------------------
    // command entries validate programmatic models with the same validator
    // ------------------------------------------------------------------

    @Test
    void testMigrateEntryValidatesProgrammaticModels() {
        assertMigrateRejected(duplicateIdAcrossContainers(),
            DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode());
        assertMigrateRejected(emptyAnd(),
            DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode());
        assertMigrateRejected(notWithTwoChildren(),
            DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode());
        assertMigrateRejected(unknownTypeNode(),
            DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE.getErrorCode());
    }

    @Test
    void testRollbackEntryValidatesProgrammaticModels() {
        assertRollbackRejected(duplicateIdAcrossContainers(),
            DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode());
        assertRollbackRejected(emptyAnd(),
            DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode());
        assertRollbackRejected(notWithTwoChildren(),
            DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode());
        assertRollbackRejected(unknownTypeNode(),
            DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE.getErrorCode());
    }

    private void assertMigrateRejected(DbPreconditionModel node, String errorCode) {
        DbMigrationModel migration = createTableMigration("1.0.0", "invalid_entry_t");
        migration.setPreconditions(List.of(node));

        NopException e = assertThrows(NopException.class,
            () -> engine.migrate(context(List.of(migration))));
        assertEquals(errorCode, e.getErrorCode());
        assertNotNull(e.getParam(ARG_VERSION), "the error is locatable by migration");
        assertFalse(tableExists("invalid_entry_t"));
        assertNull(ledgerStore().loadHistory("1.0.0"),
            "the entry validation runs before the seed row");
    }

    private void assertRollbackRejected(DbPreconditionModel node, String errorCode) {
        DbMigrationModel migration = createTableMigration("1.0.0", "invalid_rollback_t");
        migration.setPreconditions(List.of(node));

        NopException e = assertThrows(NopException.class,
            () -> engine.rollback(migration, context(List.of())));
        assertEquals(errorCode, e.getErrorCode());
        assertNotNull(e.getParam(ARG_VERSION), "the error is locatable by migration");
    }

    private static AndPrecondition duplicateIdAcrossContainers() {
        AndPrecondition root = new AndPrecondition();
        root.setId("dup-root");
        OrPrecondition nested = new OrPrecondition();
        nested.setId("dup-or");
        nested.setPreconditions(List.of(
            tableExists("dup-id", "t2", null), tableExists("other", "t3", null)));
        root.setPreconditions(List.of(tableExists("dup-id", "t1", null), nested));
        return root;
    }

    private static AndPrecondition emptyAnd() {
        AndPrecondition root = new AndPrecondition();
        root.setId("empty-and");
        root.setPreconditions(List.of());
        return root;
    }

    private static NotPrecondition notWithTwoChildren() {
        NotPrecondition not = new NotPrecondition();
        not.setId("not-two");
        not.setPreconditions(List.of(
            tableExists("n1", "t1", null), tableExists("n2", "t2", null)));
        return not;
    }

    private static DbPreconditionModel unknownTypeNode() {
        TestPreconditionEvaluation.UnknownPrecondition node =
            new TestPreconditionEvaluation.UnknownPrecondition();
        node.setId("unknown-entry");
        return node;
    }

    @Test
    void testCheckerExceptionIsNotSwallowedByContinueAtTheEngine() {
        MigrationEngine throwingEngine = new MigrationEngine() {
            @Override
            protected void registerDefaultPreconditionCheckers() {
            }
        };
        throwingEngine.registerPreconditionChecker("tableExists", new IPreconditionChecker() {
            @Override
            public String getPreconditionType() {
                return "tableExists";
            }

            @Override
            public PreconditionCheckResult check(AbstractComponentModel precondition,
                                                 PreconditionEvaluationContext context) {
                throw new NopException(ERR_DB_MIGRATION_PRECONDITION_FAILED);
            }
        });

        DbMigrationModel migration = createTableMigration("1.0.0", "throwing_t");
        migration.setPreconditions(List.of(
            tableExists("throw-leaf", "throw_source_t", PreconditionOnFail.CONTINUE)));

        NopException e = assertThrows(NopException.class,
            () -> throwingEngine.migrate(context(List.of(migration))));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_FAILED.getErrorCode(), e.getErrorCode(),
            "onFail=CONTINUE never swallows a checker exception");
        assertFalse(tableExists("throwing_t"));
    }

    @Test
    void testNestedXmlTreeIsWhatCheckPreconditionsEvaluates() {
        DbMigrationModel model = scanByVersion("1.0.0");

        // the object assertion on the same tree: container ids and derived types
        AndPrecondition root = (AndPrecondition) model.getPreconditions().get(0);
        assertEquals("__preconditions_root__", root.getId());
        assertEquals("and", PreconditionTypes.typeOf(root));
        AndPrecondition userAnd = (AndPrecondition) root.getPreconditions().get(0);
        assertEquals("root-and", userAnd.getId());
        OrPrecondition or = (OrPrecondition) userAnd.getPreconditions().get(0);
        assertEquals("level-2-or", or.getId());
        assertEquals("or", PreconditionTypes.typeOf(or));
        NotPrecondition not = (NotPrecondition) or.getPreconditions().get(0);
        assertEquals("level-3-not", not.getId());
        assertEquals("not", PreconditionTypes.typeOf(not));

        ProbeEngine probeEngine = new ProbeEngine();
        Map<String, ProbeChecker> probes = new LinkedHashMap<>();
        for (String type : List.of("tableExists", "columnExists", "dbms", "sequenceExists")) {
            ProbeChecker probe = new ProbeChecker(type);
            probes.put(type, probe);
            probeEngine.registerPreconditionChecker(type, probe);
        }

        PreconditionEvaluationResult outcome = probeEngine.evaluate(model,
            new PreconditionEvaluationContext(context(null), model, null, "PENDING", 0));

        assertFalse(outcome.isSatisfied());
        List<String> visited = new ArrayList<>();
        probes.values().forEach(probe -> visited.addAll(probe.visited));
        assertEquals(List.of("leaf-table", "leaf-column", "leaf-dbms", "leaf-sequence"),
            visited, "checkPreconditions walks exactly the leaves of the parsed tree");
        assertEquals(List.of("leaf-table:tableExists", "leaf-column:columnExists",
                "leaf-dbms:dbms", "leaf-sequence:sequenceExists"),
            leafTypes(model.getPreconditions().get(0)),
            "the same tree carries the derived type of every leaf");
    }

    private static List<String> leafTypes(DbPreconditionModel node) {
        List<String> result = new ArrayList<>();
        if (node instanceof io.nop.db.migration.model.IPreconditionContainer) {
            List<DbPreconditionModel> children =
                ((io.nop.db.migration.model.IPreconditionContainer) node).getPreconditions();
            if (children != null) {
                for (DbPreconditionModel child : children) {
                    result.addAll(leafTypes(child));
                }
            }
        } else {
            result.add(node.getId() + ":" + PreconditionTypes.typeOf(node));
        }
        return result;
    }

    // ------------------------------------------------------------------
    // end-to-end: XML file -> migrate -> final result / ledger / table
    // ------------------------------------------------------------------

    @Test
    void testNestedConditionControlsTableCreationEndToEnd() {
        MigrationContext context = fileContext(E2E_LOCATION);
        context.setFailFast(false);

        // unsatisfied: the nested tree resolves HALT from the failing tableExists
        NopException e = assertThrows(NopException.class, () -> engine.migrate(context));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_FAILED.getErrorCode(), e.getErrorCode());
        assertEquals("ctrl-exists", e.getParam(ARG_PRECONDITION_ID));
        assertFalse(tableExists("e2e_guarded_t"));
        assertEquals(LedgerStates.PENDING, ledgerStore().loadHistory("1.0.0").getState());

        // repair the condition: the same PENDING row runs on the next command
        executeSql("CREATE TABLE e2e_ctrl (id INT PRIMARY KEY)");

        MigrationResult second = engine.migrate(fileContext(E2E_LOCATION));
        assertEquals(1, second.getRecords().size());
        assertTrue(second.getRecords().get(0).isSuccess());
        assertTrue(tableExists("e2e_guarded_t"));
        assertEquals(LedgerStates.SUCCEEDED, ledgerStore().loadHistory("1.0.0").getState());

        // already applied: no-op
        MigrationResult third = engine.migrate(fileContext(E2E_LOCATION));
        assertTrue(third.getRecords().isEmpty());
    }

    // ------------------------------------------------------------------
    // no silent skip / single evaluation (source assertions)
    // ------------------------------------------------------------------

    @Test
    void testSourceHasOneNormalEvaluationAndNoSilentSkip() throws IOException {
        String source = Files.readString(engineSource(), StandardCharsets.UTF_8);

        assertEquals(2, occurrences(source, "checkPreconditions(migration,"),
            "the normal path and the read-only migrate --dry-run mirror share the single evaluator "
                + "(2676-wi14 Phase 3: the dry-run is a mirror, not a second evaluator)");
        assertEquals(1, occurrences(source, "checkPreconditionsFailClosed(migration,"),
            "the resume fail-closed re-check is separately named");
        assertEquals(2, occurrences(source, "evaluatePreconditions(migration, context)"),
            "one shared evaluator entry for both paths");
        Matcher nullChecker = Pattern.compile("checker == null").matcher(source);
        while (nullChecker.find()) {
            String tail = source.substring(nullChecker.end(),
                Math.min(source.length(), nullChecker.end() + 160));
            assertTrue(tail.contains("throw"),
                "a null checker is always a typed error, never a skip");
        }
        assertFalse(source.contains("preconditionCheckers.get("),
            "dispatch goes through the evaluator's type table, not a Class lookup");

        Pattern emptyCatch = Pattern.compile("catch\\s*\\([^)]*\\)\\s*\\{\\s*}");
        for (Path file : preconditionSources()) {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            assertFalse(emptyCatch.matcher(text).find(), "empty catch block in " + file);
            assertFalse(text.contains("continue;"),
                "no silent-skip branch in the precondition package: " + file);
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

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

    private MigrationContext fileContext(String location) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setInstalledBy("test-user");
        context.setMigrationPaths(List.of(location));
        return context;
    }

    private MigrationLedgerStore ledgerStore() {
        return new MigrationHistoryManager(jdbcTemplate, "default").getLedgerStore();
    }

    private DbMigrationModel scanByVersion(String version) {
        List<DbMigrationModel> migrations = new MigrationFileScanner()
            .scan("/nop/db-migration/preconditions-v2/valid", MigrationParseMode.STRICT);
        for (DbMigrationModel migration : migrations) {
            if (version.equals(migration.getVersion())) {
                return migration;
            }
        }
        throw new IllegalStateException("no fixture with version " + version);
    }

    private static TableExistsPrecondition tableExists(String id, String tableName,
                                                       PreconditionOnFail onFail) {
        TableExistsPrecondition node = new TableExistsPrecondition();
        node.setId(id);
        node.setTableName(tableName);
        node.setOnFail(onFail);
        node.setExpect(PreconditionExpect.EXISTS);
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

    private Path engineSource() {
        return moduleRoot().resolve("src/main/java/io/nop/db/migration/core/MigrationEngine.java");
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

    private static int occurrences(String text, String token) {
        int count = 0;
        Matcher matcher = Pattern.compile(Pattern.quote(token)).matcher(text);
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    static class DerivedTableExists extends TableExistsPrecondition {
    }

    /**
     * Engine exposing the protected evaluation entry to the test and registering only
     * the probes the test installs.
     */
    static final class ProbeEngine extends MigrationEngine {
        @Override
        protected void registerDefaultPreconditionCheckers() {
        }

        PreconditionEvaluationResult evaluate(DbMigrationModel migration,
                                              PreconditionEvaluationContext context) {
            return checkPreconditions(migration, context);
        }
    }

    static final class ProbeChecker implements IPreconditionChecker {
        private final String type;
        final List<String> visited = new ArrayList<>();

        ProbeChecker(String type) {
            this.type = type;
        }

        @Override
        public String getPreconditionType() {
            return type;
        }

        @Override
        public PreconditionCheckResult check(AbstractComponentModel precondition,
                                             PreconditionEvaluationContext context) {
            visited.add(((io.nop.db.migration.model.DbPreconditionModel) precondition).getId());
            return PreconditionCheckResult.unsatisfied("probe [" + type + "]");
        }
    }

    static final class CountingChecker implements IPreconditionChecker {
        int count;
        final List<String> visited = new ArrayList<>();

        @Override
        public String getPreconditionType() {
            return "tableExists";
        }

        @Override
        public PreconditionCheckResult check(AbstractComponentModel precondition,
                                             PreconditionEvaluationContext context) {
            count++;
            visited.add(((io.nop.db.migration.model.DbPreconditionModel) precondition).getId());
            return PreconditionCheckResult.satisfied();
        }
    }

}
