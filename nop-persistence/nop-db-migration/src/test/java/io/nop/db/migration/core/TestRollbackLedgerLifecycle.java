/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.api.BeforeImage;
import io.nop.db.migration.api.BeforeImageDocument;
import io.nop.db.migration.api.BeforeImageKey;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.IBeforeImageContentAccess;
import io.nop.db.migration.api.IBeforeImageProvider;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.model.UpdateDataChange;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Rollback ledger lifecycle (plan Phase 4): a failing inverse leaves the version {@code DIRTY}
 * with the successful inverses kept and the remaining ones unexecuted, the file-driven
 * migrate -> rollback -> migrate path allocates a new apply attempt, and the full
 * capture -> store -> provider -> evaluate -> generate -> render -> execute -> ledger chain is
 * proven by ledger rows and recorded probes (no direct call to an internal method).
 *
 * <p><b>H2 boundary</b>: H2 commits DDL implicitly; the assertions are structure and ledger
 * state only and never claim DDL transaction rollback (the real-database matrix is WI17).</p>
 */
class TestRollbackLedgerLifecycle extends BeforeImageTestSupport {

    private static final String VERSION = "1.0.0";
    private static final String FILE_PATH = "/nop/db-migration/wi11-roundtrip";

    // ------------------------------------------------------------------
    // failed inverse: DIRTY, succeeded inverses kept, the rest not executed
    // ------------------------------------------------------------------

    @Test
    void testInverseFailureLeavesDirtyAndSkipsTheRemainingInverses() {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(VERSION);
        migration.setDescription("three positions, the second inverse fails");
        migration.setFailOnError(false);
        migration.setChangeset(List.of(
                createTable("c-a", "lfc_a"), createTable("c-b", "lfc_b"),
                createTable("c-c", "lfc_c")));
        // pairing: rollback[j] compensates forward[j]; execution is the stable reverse
        // [r-c, r-b, r-a]: r-c succeeds, r-b fails, r-a must never run
        migration.setRollback(rollbackOf(
                sql("r-a", "DROP TABLE lfc_a"),
                sql("r-b", "DROP TABLE lfc_no_such_table"),
                sql("r-c", "DROP TABLE lfc_c")));
        MigrationContext context = allowDestructive(List.of(migration));
        // the explicit rollback uses the SQL escape hatch: it is allowed here explicitly
        context.setSqlEscapeHatchPolicy(io.nop.db.migration.SqlEscapeHatchPolicy.ALLOW);
        engine.migrate(context);

        MigrationResult result = engine.rollback(RollbackSelection.last(), context);

        assertFalse(result.isSuccess(), "a failed inverse is a failed command");
        NopDbMigrationHistory history = store.loadHistory(VERSION);
        assertEquals(LedgerStates.DIRTY, history.getState(),
                "failOnError=false does not cross DIRTY");
        int rollbackAttempt = history.getAttempt();
        assertEquals(Integer.valueOf(2), rollbackAttempt);

        Map<Integer, NopDbMigrationChange> inverseByPosition = new LinkedHashMap<>();
        for (NopDbMigrationChange row : store.loadChanges(VERSION, rollbackAttempt)) {
            if (LedgerRunKind.ROLLBACK.name().equals(row.getRunKind())) {
                inverseByPosition.put(row.getChangeOrder(), row);
            }
        }
        // the pairing position is the execution index: position 0 (r-c) runs first,
        // position 1 (r-b) fails, position 2 (r-a) is never executed
        assertEquals(LedgerStates.SUCCEEDED, inverseByPosition.get(0).getState(),
                "the first executed inverse succeeded and is kept");
        assertEquals(LedgerStates.FAILED, inverseByPosition.get(1).getState());
        assertEquals(LedgerStates.SKIPPED, inverseByPosition.get(2).getState(),
                "the remaining inverse is recorded SKIPPED, never executed");

        Map<String, NopDbMigrationChange> forward = new LinkedHashMap<>();
        for (NopDbMigrationChange row : store.loadChanges(VERSION, 1)) {
            forward.put(row.getChangeId(), row);
        }
        assertEquals(LedgerStates.COMPENSATED, forward.get("c-c").getState());
        assertEquals(Integer.valueOf(rollbackAttempt), forward.get("c-c").getCompensatedByAttempt());
        assertEquals(LedgerStates.COMPENSATION_FAILED, forward.get("c-b").getState());
        assertNull(forward.get("c-b").getCompensatedByAttempt(),
                "a failed inverse never writes compensated_by_attempt");
        assertEquals(LedgerStates.SUCCEEDED, forward.get("c-a").getState(),
                "the forward row of the skipped inverse is untouched");

        assertFalse(tableExists("lfc_c"), "the succeeded inverse really executed");
        assertTrue(tableExists("lfc_b"), "the failed inverse left its forward effect");
        assertTrue(tableExists("lfc_a"), "the skipped inverse executed nothing");
    }

    // ------------------------------------------------------------------
    // end to end file driven: migrate -> rollback -> migrate again
    // ------------------------------------------------------------------

    @Test
    void testFileDrivenMigrateRollbackMigrateUsesANewAttempt() {
        engine.migrate(fileContext());
        assertFalse(tableExists("wi11_rt_a"));
        assertTrue(tableExists("wi11_rt_b"));
        assertEquals(Integer.valueOf(1), store.loadHistory("1.0.0").getAttempt());

        assertTrue(engine.rollback(RollbackSelection.count(2), fileContext()).isSuccess());
        assertFalse(tableExists("wi11_rt_a"));
        assertFalse(tableExists("wi11_rt_b"));
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.0").getState());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.1").getState());
        assertEquals(Integer.valueOf(2), store.loadHistory("1.0.0").getAttempt(),
                "the rollback has its own attempt");
        assertNoApplyResidue("1.0.0");
        assertNoApplyResidue("1.0.1");

        engine.migrate(fileContext());
        assertFalse(tableExists("wi11_rt_a"), "the rolled back version is applied again");
        assertTrue(tableExists("wi11_rt_b"), "both migrations re-applied: the rename ran again");
        for (String version : List.of("1.0.0", "1.0.1")) {
            NopDbMigrationHistory history = store.loadHistory(version);
            assertEquals(LedgerStates.SUCCEEDED, history.getState(), version);
            assertEquals(Integer.valueOf(3), history.getAttempt(),
                    "the second migrate allocates a new apply attempt: " + version);
            assertEquals(Integer.valueOf(3), history.getApplyAttempt(), version);
        }
    }

    // ------------------------------------------------------------------
    // wiring: capture -> store -> provider -> evaluate -> generate ->
    //         render -> execute -> ledger
    // ------------------------------------------------------------------

    @Test
    void testWiringProvesTheWholeChainFromLedgerRowsAndProbes() {
        WiringProbeEngine probe = new WiringProbeEngine();
        DbMigrationModel migration = migration(VERSION, changes(
                insertData("c0", BIZ_TABLE, "id", 1L, "name", "Alice"),
                addColumn("c1", "bi_missing_table", "col")));
        MigrationContext context = newContext(List.of(migration));
        List<SQL> executed = new ArrayList<>();
        context.setJdbcTemplate(recordingSqlTemplate(executed));

        assertThrows(NopException.class, () -> probe.migrate(context));

        // capture really ran on the apply path and the image was stored in the ledger
        assertTrue(probe.events.contains("capture:c0"), probe.events.toString());
        assertTrue(probe.events.contains("stored:c0:CAPTURED"), probe.events.toString());
        assertEquals("CAPTURED", store.loadBeforeImageHeader(VERSION, 1, "c0").getBeforeImageStatus());
        assertNotNull(store.loadBeforeImageContent(VERSION, 1, "c0"),
                "the content is in the ledger");

        // the provider of the same command was consulted by the compensability decision
        assertFalse(probe.providerAnswers.isEmpty(),
                "the compensation decision really asked the before-image provider");
        assertTrue(probe.providerAnswers.contains("CAPTURED:DATA"),
                probe.providerAnswers.toString());

        // the inverse was generated, rendered and executed
        assertTrue(probe.events.stream().anyMatch(e -> e.startsWith("execute:inv:c0")),
                probe.events.toString());
        SQL inverse = singleDataInverse(executed, "DELETE FROM", "BIZ_CUSTOMER");
        assertEquals("DELETE FROM biz_customer WHERE ID = ?", inverse.getText());
        assertEquals(List.of(1L), inverse.getParams(), "the PK is a bound parameter");

        // ledger rows: the forward row is compensated, the inverse row belongs to its own attempt
        NopDbMigrationChange forward = store.loadChange(VERSION, 1, "c0");
        assertEquals(LedgerStates.COMPENSATED, forward.getState());
        assertNotNull(forward.getCompensatedByAttempt());
        List<NopDbMigrationChange> inverseRows = store.loadChangesByApplyAttempt(
                VERSION, 1, LedgerRunKind.ROLLBACK.name());
        assertEquals(1, inverseRows.size());
        assertEquals("deleteData", inverseRows.get(0).getChangeType());
        assertEquals(LedgerStates.SUCCEEDED, inverseRows.get(0).getState());
        assertEquals(forward.getCompensatedByAttempt(), inverseRows.get(0).getAttempt());
        assertEquals(0, countCustomers(), "the inverse really deleted the row");
        assertEquals(LedgerStates.FAILED, store.loadHistory(VERSION).getState(),
                "a compensated failure is FAILED, never SUCCEEDED");
    }

    // ------------------------------------------------------------------
    // no silent continue (source audit)
    // ------------------------------------------------------------------

    @Test
    void testRollbackLoopsHaveNoSilentContinue() throws Exception {
        List<String> engine = readLines(moduleRoot().resolve(
                "src/main/java/io/nop/db/migration/core/MigrationEngine.java"));
        List<String> resolver = readLines(moduleRoot().resolve(
                "src/main/java/io/nop/db/migration/core/InverseChangeResolver.java"));

        // the per-version execution loop: only the succeeded-inverse completion and the
        // already-compensated forward row are skipped, each after a ledger state check
        List<Integer> executeContinues = continueLines(engine,
                methodRange(engine, "private MigrationResult executeRollbackTarget("));
        assertEquals(2, executeContinues.size(), "new rollback-loop continue: " + executeContinues);
        for (int line : executeContinues) {
            String context = joined(engine, line - 8, line);
            assertTrue(context.contains("SUCCEEDED") || context.contains("COMPENSATED"),
                    "a continue must be justified by a ledger state: " + context);
        }

        // the inverse resolver: every continue is either a consumed/skipped position or a
        // typed issue that already rejects the whole resolution
        List<Integer> resolverContinues = continueLines(resolver, new int[]{0, resolver.size()});
        assertEquals(8, resolverContinues.size(), "new resolver continue: " + resolverContinues);
        for (int line : resolverContinues) {
            String context = joined(resolver, line - 8, line);
            assertTrue(context.contains("state.add(") || context.contains("isSkipped")
                            || context.contains("ALREADY_SATISFIED"),
                    "a continue must carry a typed issue, a skipped position or a state: " + context);
        }
    }

    // ------------------------------------------------------------------
    // sensitive content during rollback
    // ------------------------------------------------------------------

    @Test
    void testBeforeImageContentNeverReachesRollbackLogsPlanOrErrors() {
        String sentinel = "SENTINEL-SECRET-42";
        insertCustomer(1L, sentinel, "10.50", "2026-01-02T03:04:05", "note");
        UpdateDataChange change = updateData("c0", BIZ_TABLE, "id = 1", "name", "changed");
        DbMigrationModel migration = migration(VERSION, List.of(change));
        MigrationContext context = newContext(List.of(migration));
        seedSucceededApply(migration, List.of(change), context);
        executeSql("UPDATE biz_customer SET NAME = 'changed' WHERE ID = 1");

        Logger logger = (Logger) LoggerFactory.getLogger("io.nop.db.migration");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            RollbackPlan plan = engine.planRollback(RollbackSelection.last(), context);
            assertFalse(plan.toString().contains(sentinel), "the dry-run plan carries no content");
            assertEquals("CAPTURED", plan.getEntries().get(0).getBeforeImageStatus());

            assertTrue(engine.rollback(RollbackSelection.last(), context).isSuccess());
            assertEquals(sentinel, customerName(1L), "the old value was restored");

            NopException rejected = assertThrows(NopException.class,
                    () -> engine.rollback(RollbackSelection.last(), context));
            assertFalse(rejected.getMessage().contains(sentinel),
                    "a typed rejection never carries the content");
        } finally {
            logger.detachAppender(appender);
        }
        for (ILoggingEvent event : appender.list) {
            assertFalse(event.getFormattedMessage().contains(sentinel),
                    "the before-image content never reaches a rollback log: "
                            + event.getFormattedMessage());
        }
    }

    // ------------------------------------------------------------------
    // probes
    // ------------------------------------------------------------------

    private final class WiringProbeEngine extends MigrationEngine {
        final List<String> events = new ArrayList<>();
        final List<String> providerAnswers = new ArrayList<>();

        @Override
        protected MigrationCommandSession newCommandSession(MigrationContext context,
                                                            MigrationLedgerStore store) {
            return new MigrationCommandSession(context, store,
                    new RecordingProvider(new LedgerBeforeImageProvider(store), providerAnswers));
        }

        @Override
        protected void captureBeforeImage(MigrationCommandSession session, MigrationLedgerStore store,
                                          NopDbMigrationChange changeRow, DbChangeModel change,
                                          String version, int changeOrder, MigrationContext context) {
            events.add("capture:" + change.getId());
            super.captureBeforeImage(session, store, changeRow, change, version, changeOrder, context);
            NopDbMigrationChange header = store.loadBeforeImageHeader(version,
                    changeRow.getAttempt(), changeRow.getChangeId());
            events.add("stored:" + change.getId() + ":"
                    + (header == null ? "none" : header.getBeforeImageStatus()));
        }

        @Override
        protected void executeChange(DbChangeModel change, MigrationContext context,
                                     io.nop.db.migration.api.IMigrationRenderer renderer,
                                     String version, int changeOrder) {
            events.add("execute:" + change.getId() + ":" + change.getType());
            super.executeChange(change, context, renderer, version, changeOrder);
        }
    }

    private static final class RecordingProvider implements IBeforeImageProvider,
            IBeforeImageContentAccess {
        private final LedgerBeforeImageProvider delegate;
        private final List<String> answers;

        RecordingProvider(LedgerBeforeImageProvider delegate, List<String> answers) {
            this.delegate = delegate;
            this.answers = answers;
        }

        @Override
        public BeforeImage lookup(BeforeImageKey key, BeforeImageRequirement requirement) {
            BeforeImage image = delegate.lookup(key, requirement);
            answers.add(image == null ? "null"
                    : image.getStatus() + ":" + image.getCaptured());
            return image;
        }

        @Override
        public BeforeImageDocument readDocument(BeforeImageKey key) {
            return delegate.readDocument(key);
        }

        @Override
        public String toString() {
            return "RecordingProvider{delegate=" + delegate.getClass().getSimpleName() + '}';
        }
    }

    // ------------------------------------------------------------------
    // seeded apply evidence (only where the strict forward data plane is WI18)
    // ------------------------------------------------------------------

    private int seedSucceededApply(DbMigrationModel migration, List<DbChangeModel> changes,
                                   MigrationContext context) {
        String version = migration.getVersion();
        NopDbMigrationHistory seed = store.getLedgerModel().newHistoryEntity();
        seed.setVersion(version);
        seed.setState(LedgerStates.PENDING);
        seed.setAttempt(0);
        seed.setApplyAttempt(0);
        seed.setInstalledOn(LocalDateTime.now());
        store.insertHistoryIfAbsent(seed);

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("installedBy", "lifecycle-test");
        metadata.put("installedOn", LocalDateTime.now());
        int attempt = store.beginApply(version, LedgerStates.PENDING, 0, false, metadata);
        MigrationCommandSession session = newSession(context);
        List<MigrationEngine.PreparedChange> prepared = engine.prepareChanges(version, changes);
        for (int i = 0; i < changes.size(); i++) {
            NopDbMigrationChange row = engine.newChangeRow(store, version, attempt, attempt,
                    LedgerRunKind.APPLY, i, prepared.get(i), LedgerStates.RUNNING);
            store.insertChange(row);
            new BeforeImageCapturer(context, session, engine.getHandlerRegistry())
                    .captureAndStore(store, row, changes.get(i), version, i);
            store.finishChange(row, LedgerStates.SUCCEEDED, 0L, null, null);
        }
        store.finishApply(version, attempt, LedgerStates.SUCCEEDED, 0L, null, null);
        return attempt;
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------
    /**
     * After a successful rollback no forward row is left {@code SUCCEEDED} (only an
     * {@code ALREADY_SATISFIED} position keeps its state by design) and every inverse row of
     * the rollback attempt is terminal.
     */
    private void assertNoApplyResidue(String version) {
        NopDbMigrationHistory history = store.loadHistory(version);
        for (NopDbMigrationChange row : store.loadChanges(version, history.getApplyAttempt())) {
            if (!LedgerRunKind.APPLY.name().equals(row.getRunKind())) {
                continue;
            }
            assertTrue(LedgerStates.COMPENSATED.equals(row.getState())
                            || LedgerStates.ALREADY_SATISFIED.equals(row.getState()),
                    version + " leaves a residual forward state " + row.getState()
                            + " at " + row.getChangeId());
        }
        for (NopDbMigrationChange row : store.loadChanges(version, history.getAttempt())) {
            if (LedgerRunKind.ROLLBACK.name().equals(row.getRunKind())) {
                assertEquals(LedgerStates.SUCCEEDED, row.getState(), version + " inverse residue");
            }
        }
    }


    private MigrationContext fileContext() {
        MigrationContext context = newContext(List.of());
        context.setMigrationPaths(new ArrayList<>(List.of(FILE_PATH)));
        context.setAllowDestructiveRollback(true);
        return context;
    }

    private MigrationContext allowDestructive(List<DbMigrationModel> migrations) {
        MigrationContext context = newContext(migrations);
        context.setAllowDestructiveRollback(true);
        return context;
    }

    private String customerName(long id) {
        return jdbcTemplate.findFirst(SQL.begin()
                .sql("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = ?", id).end(),
                (record, rowNumber, columnIndex) -> record.getString(0));
    }

    private SQL singleDataInverse(List<SQL> statements, String verb, String table) {
        List<SQL> matches = new ArrayList<>();
        for (SQL statement : statements) {
            if (statement.getText().toUpperCase(Locale.ENGLISH).startsWith(verb + " " + table)) {
                matches.add(statement);
            }
        }
        assertEquals(1, matches.size(), "exactly one data inverse is executed: " + statements);
        return matches.get(0);
    }

    private IJdbcTemplate recordingSqlTemplate(List<SQL> statements) {
        return (IJdbcTemplate) Proxy.newProxyInstance(
                IJdbcTemplate.class.getClassLoader(), new Class<?>[]{IJdbcTemplate.class},
                (proxy, method, args) -> {
                    if (args != null && args.length > 0 && args[0] instanceof SQL
                            && ("executeUpdate".equals(method.getName())
                            || "executeQuery".equals(method.getName()))) {
                        statements.add((SQL) args[0]);
                    }
                    try {
                        return method.invoke(jdbcTemplate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static Path moduleRoot() {
        Path dir = Paths.get("").toAbsolutePath().normalize();
        while (dir != null) {
            if (Files.isRegularFile(dir.resolve("pom.xml")) && Files.isDirectory(dir.resolve("src/main/java"))) {
                return dir;
            }
            Path nested = dir.resolve(Paths.get("nop-persistence", "nop-db-migration"));
            if (Files.isRegularFile(nested.resolve("pom.xml"))) {
                return nested;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("cannot locate the module root from " + Paths.get("").toAbsolutePath());
    }

    private static List<String> readLines(Path file) throws Exception {
        return Files.readAllLines(file, StandardCharsets.UTF_8);
    }

    private static int[] methodRange(List<String> lines, String signatureStart) {
        int start = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).trim().startsWith(signatureStart)) {
                start = i;
                break;
            }
        }
        assertTrue(start >= 0, "method not found: " + signatureStart);
        int end = lines.size();
        for (int i = start + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.startsWith("    private ") || line.startsWith("    protected ")
                    || line.startsWith("    public ")) {
                end = i;
                break;
            }
        }
        return new int[]{start, end};
    }

    private static List<Integer> continueLines(List<String> lines, int[] range) {
        List<Integer> found = new ArrayList<>();
        for (int i = range[0]; i < range[1]; i++) {
            if (lines.get(i).trim().equals("continue;")) {
                found.add(i);
            }
        }
        return found;
    }

    private static String joined(List<String> lines, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, from); i <= to && i < lines.size(); i++) {
            sb.append(lines.get(i)).append('\n');
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // model builders
    // ------------------------------------------------------------------

    private static RollbackDefinition rollbackOf(DbChangeModel... changes) {
        RollbackDefinition rollback = new RollbackDefinition();
        rollback.setChanges(Arrays.asList(changes));
        return rollback;
    }

    private static CreateTableChange createTable(String id, String table) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName(table);
        io.nop.db.migration.model.ColumnDefinition column =
                new io.nop.db.migration.model.ColumnDefinition();
        column.setName("id");
        column.setType(io.nop.commons.type.StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(List.of(column));
        return change;
    }

    private static SqlChange sql(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setReason("phase 4 lifecycle probe");
        change.setBody(body);
        return change;
    }
}
