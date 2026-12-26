/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.EqlChange;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.executor.CreateViewExecutor;
import io.nop.db.migration.render.MigrationRenderer;
import io.nop.db.migration.model.DbTypeFilterChange;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXECUTE_MARK_REMOVED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DB_TYPE_FILTER_NESTED_CHANGE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_CONTEXT_EXPRESSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEGACY_ELEMENT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MULTIPLE_DEFAULT_VALUES;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_REASON_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_TYPE_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VIEW_BODY_CONFLICT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI1 migration model v2 contract: typed defaults, EQL-bearing fields, the eql change,
 * strict/legacy parsing, and context expression matching.
 */
class TestMigrationV2Contract extends AbstractMigrationTestCase {

    private static final String V2_PATH = "/nop/db-migration/v2-contract";
    private static final String V2_INVALID = "/nop/db-migration/v2-invalid";
    private static final String LEGACY_CHAIN = "/nop/db-migration/legacy-chain";
    private static final String CONTEXT_CHAIN = "/nop/db-migration/context-chain";
    private static final String LEGACY_ELEMENTS = "/nop/db-migration/legacy-elements";
    private static final String MIGRATIONS_DIR = "/nop/db-migration/migrations";
    private static final String EQL_INVALID = "/nop/db-migration/eql-invalid";
    private static final String LABEL_CHAIN = "/nop/db-migration/label-chain";

    private final MigrationFileScanner scanner = new MigrationFileScanner();

    @Test
    void testV2SampleParsesEveryNewElement() {
        List<DbMigrationModel> migrations = scanner.scan(Collections.singletonList(V2_PATH));
        assertEquals(1, migrations.size());
        DbMigrationModel model = migrations.get(0);

        CreateTableChange createTable = (CreateTableChange) change(model, "t1");
        ColumnDefinition name = column(createTable, "name");
        assertEquals("unknown", name.getDefaultString());
        ColumnDefinition age = column(createTable, "age");
        assertEquals(0, age.getDefaultNumeric().intValue());
        ColumnDefinition active = column(createTable, "active");
        assertEquals(Boolean.TRUE, active.getDefaultBoolean());
        assertNotNull(column(createTable, "birthday").getDefaultDate());
        assertNotNull(column(createTable, "created_at").getDefaultDateTime());

        AlterColumnChange alter = (AlterColumnChange) change(model, "a1");
        assertEquals("n/a", alter.getNewDefaultString());

        CreateViewChange view = (CreateViewChange) change(model, "v1");
        assertTrue(view.getBody().contains("from TestV2"), view.getBody());

        EqlChange eql = (EqlChange) change(model, "e1");
        assertTrue(eql.getBody().startsWith("update TestV2"), eql.getBody());

        SqlChange sql = (SqlChange) change(model, "s1");
        assertEquals("contract sample", sql.getReason());

        assertNotNull(model.getRollback());
        assertEquals(2, model.getRollback().getChanges().size());
    }

    @Test
    void testMultipleDefaultKindsRejected() {
        NopException e = assertThrows(NopException.class,
            () -> load(V2_INVALID + "/V2.0.1__default_mutex_invalid.migration.xml", MigrationParseMode.STRICT));
        assertEquals(ERR_DB_MIGRATION_MULTIPLE_DEFAULT_VALUES.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testViewBodyAndSelectSqlRejectedWhenBothPresent() {
        // legacy mode lets selectSql through the precheck so the model-level mutex is exercised
        NopException e = assertThrows(NopException.class,
            () -> load(V2_INVALID + "/V2.0.2__view_body_mutex_invalid.migration.xml", MigrationParseMode.LEGACY));
        assertEquals(ERR_DB_MIGRATION_VIEW_BODY_CONFLICT.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testExecuteMarkRejectedInBothModes() {
        for (MigrationParseMode mode : MigrationParseMode.values()) {
            NopException e = assertThrows(NopException.class,
                () -> load(V2_INVALID + "/V2.0.3__execute_mark.migration.xml", mode), mode.name());
            assertEquals(ERR_DB_MIGRATION_EXECUTE_MARK_REMOVED.getErrorCode(), e.getErrorCode(), mode.name());
        }
    }

    @Test
    void testStrictIsDefaultAndRejectsLegacyChain() {
        NopException e = assertThrows(NopException.class,
            () -> scanner.scan(Collections.singletonList(LEGACY_CHAIN)));
        assertEquals(ERR_DB_MIGRATION_LEGACY_ELEMENT.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testLegacyModeParsesChainAndRecordsWarnings() {
        List<DbMigrationModel> migrations = scanner.scan(Collections.singletonList(LEGACY_CHAIN),
            MigrationParseMode.LEGACY);
        assertEquals(5, migrations.size());
        assertTrue(migrations.get(3).getLegacyWarnings().stream().anyMatch(w -> w.contains("selectSql")),
            "the v1 view body must be recorded as a legacy warning");
        assertTrue(migrations.get(4).getLegacyWarnings().stream().anyMatch(w -> w.contains("sql without reason")),
            "sql without reason must be recorded as a legacy warning");
    }

    @Test
    void testLegacyMigrationsDirectoryParsesEveryFixture() {
        assertThrows(NopException.class, () -> scanner.scan(Collections.singletonList(MIGRATIONS_DIR)),
            "strict mode must reject the legacy fixtures");

        List<DbMigrationModel> migrations = scanner.scan(Collections.singletonList(MIGRATIONS_DIR),
            MigrationParseMode.LEGACY);
        assertEquals(14, migrations.size());
        for (DbMigrationModel migration : migrations) {
            assertNotNull(migration.getVersion());
            assertFalse(migration.getChangeset().isEmpty(), migration.getVersion());
            for (DbChangeModel change : migration.getChangeset()) {
                assertNotNull(change.getType(),
                    "every change must be typed: " + migration.getVersion() + "/" + change.getId());
            }
        }
    }

    @Test
    void testCanonicalProjectionIgnoresNonSemanticFields() {
        DbMigrationModel model = load(V2_PATH + "/V2.0.0__v2_all_elements.migration.xml", MigrationParseMode.STRICT);
        String canonical = MigrationCanonicalizer.canonicalize(model);

        model.setDescription("another description");
        model.setAuthor("someone else");
        model.setContexts("dev");
        model.setLabels("other");
        assertEquals(canonical, MigrationCanonicalizer.canonicalize(model),
            "description/author/contexts/labels must not participate in the checksum projection");
    }

    @Test
    void testCanonicalProjectionNormalizesEqlWhitespace() {
        DbMigrationModel model = load(V2_PATH + "/V2.0.0__v2_all_elements.migration.xml", MigrationParseMode.STRICT);
        CreateViewChange view = (CreateViewChange) change(model, "v1");
        String canonical = MigrationCanonicalizer.canonicalize(model);

        view.setBody("select  o.id,\n   o.name from TestV2 o where o.active = true");
        assertEquals(canonical, MigrationCanonicalizer.canonicalize(model),
            "whitespace-only EQL changes must not change the canonical projection");
    }

    @Test
    void testCanonicalProjectionChangesWithSemanticChange() {
        DbMigrationModel model = load(V2_PATH + "/V2.0.0__v2_all_elements.migration.xml", MigrationParseMode.STRICT);
        String canonical = MigrationCanonicalizer.canonicalize(model);

        CreateTableChange table = (CreateTableChange) change(model, "t1");
        column(table, "age").setDefaultNumeric(1);
        assertNotEquals(canonical, MigrationCanonicalizer.canonicalize(model),
            "a semantic change must change the canonical projection");
    }

    @Test
    void testLegacyChainMigratesOnH2() {
        MigrationEngine engine = new MigrationEngine();
        MigrationContext context = newContext(LEGACY_CHAIN);
        context.setParseMode(MigrationParseMode.LEGACY);

        MigrationResult result = engine.migrate(context);

        assertEquals(5, result.getRecords().size());
        for (MigrationRecord record : result.getRecords()) {
            assertTrue(record.isSuccess(), record.getVersion() + ": " + record.getErrorMessage());
        }
        assertTrue(tableExists("test_legacy"), "the legacy chain must create its table");
        assertTrue(tableExists("test_legacy_view"), "the legacy selectSql view must be created");
    }

    @Test
    void testEqlBodyMustBeSingleDmlStatement() {
        assertInvalidEql(EQL_INVALID + "/select_eql.migration.xml");
        assertInvalidEql(EQL_INVALID + "/multi_eql.migration.xml");
    }

    @Test
    void testViewBodyMustBeSelect() {
        assertInvalidEql(EQL_INVALID + "/view_body_dml.migration.xml");
    }

    @Test
    void testEmptySqlReasonRejectedInStrictMode() {
        NopException e = assertThrows(NopException.class,
            () -> load(LEGACY_ELEMENTS + "/sql_empty_reason.migration.xml", MigrationParseMode.STRICT));
        assertEquals(ERR_DB_MIGRATION_SQL_REASON_REQUIRED.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testLabelFilterIsWiredIntoEngine() {
        MigrationEngine engine = new MigrationEngine();
        MigrationContext context = newContext(LABEL_CHAIN);
        context.setLabels(List.of("a"));

        engine.migrate(context);

        assertTrue(tableExists("label_a"), "the label a migration must run when label a is active");
        assertFalse(tableExists("label_b"), "the label b migration must be filtered out");
    }

    @Test
    void testContextExpressionGrammar() {
        assertTrue(ContextExpression.parse("prod").matches(Set.of("prod")));
        assertFalse(ContextExpression.parse("prod").matches(Set.of("dev")));
        assertTrue(ContextExpression.parse("prod,dev").matches(Set.of("dev")));
        assertTrue(ContextExpression.parse("prod and !test").matches(Set.of("prod")));
        assertFalse(ContextExpression.parse("prod and !test").matches(Set.of("prod", "test")));
        assertTrue(ContextExpression.parse("(a or b) and c").matches(Set.of("b", "c")));
        assertTrue(ContextExpression.parse("").matches(Set.of()));

        NopException e = assertThrows(NopException.class, () -> ContextExpression.parse("a and"));
        assertEquals(ERR_DB_MIGRATION_INVALID_CONTEXT_EXPRESSION.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testMigrationContextMatchesContextByExpression() {
        MigrationContext context = new MigrationContext();
        context.setContext("prod,monitor");
        assertTrue(context.matchesContext("prod"));
        assertTrue(context.matchesContext("prod and monitor"));
        assertFalse(context.matchesContext("dev"));
        assertTrue(context.matchesContext(null), "no expression matches everything");
    }

    @Test
    void testContextFilterIsWiredIntoEngine() {
        MigrationEngine engine = new MigrationEngine();
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setMigrationPaths(Collections.singletonList(CONTEXT_CHAIN));
        context.setContext("prod");
        context.setFailFast(true);
        // the fixture deliberately uses the <sql> escape hatch
        context.setSqlEscapeHatchPolicy(io.nop.db.migration.SqlEscapeHatchPolicy.ALLOW);

        engine.migrate(context);

        assertTrue(tableExists("ctx_prod"), "the prod migration must run under context prod");
        assertFalse(tableExists("ctx_dev"), "the dev migration must be filtered out under context prod");
    }

    @Test
    void testCustomAliasStrictRejectedLegacyAccepted() {
        assertStrictRejected(LEGACY_ELEMENTS + "/custom_alias.migration.xml", ERR_DB_MIGRATION_LEGACY_ELEMENT.getErrorCode());
        DbMigrationModel model = load(LEGACY_ELEMENTS + "/custom_alias.migration.xml", MigrationParseMode.LEGACY);
        assertEquals(1, model.getLegacyWarnings().size());
    }

    @Test
    void testRawDefaultStrictRejectedLegacyAccepted() {
        assertStrictRejected(LEGACY_ELEMENTS + "/raw_default.migration.xml", ERR_DB_MIGRATION_LEGACY_ELEMENT.getErrorCode());
        DbMigrationModel model = load(LEGACY_ELEMENTS + "/raw_default.migration.xml", MigrationParseMode.LEGACY);
        assertEquals(1, model.getLegacyWarnings().size());
    }

    @Test
    void testSqlWithoutReasonStrictRejected() {
        assertStrictRejected(LEGACY_ELEMENTS + "/sql_no_reason.migration.xml", ERR_DB_MIGRATION_SQL_REASON_REQUIRED.getErrorCode());
        DbMigrationModel model = load(LEGACY_ELEMENTS + "/sql_no_reason.migration.xml", MigrationParseMode.LEGACY);
        assertFalse(model.getLegacyWarnings().isEmpty());
    }

    @Test
    void testDbTypeFilterNestedSemanticChangeRejectedInBothModes() {
        for (MigrationParseMode mode : MigrationParseMode.values()) {
            NopException e = assertThrows(NopException.class,
                () -> load(LEGACY_ELEMENTS + "/nested_semantic_filter.migration.xml", mode), mode.name());
            assertEquals(ERR_DB_MIGRATION_DB_TYPE_FILTER_NESTED_CHANGE.getErrorCode(), e.getErrorCode(), mode.name());
        }
    }

    @Test
    void testDeclaredTypeMismatchRejectedInBothModes() {
        for (MigrationParseMode mode : MigrationParseMode.values()) {
            NopException e = assertThrows(NopException.class,
                () -> load(LEGACY_ELEMENTS + "/type_mismatch.migration.xml", mode), mode.name());
            assertEquals(ERR_DB_MIGRATION_TYPE_MISMATCH.getErrorCode(), e.getErrorCode(), mode.name());
        }
    }

    @Test
    void testEqlChangeWithoutOrmRuntimeFailsLoudlyWithTypedError() {
        MigrationEngine engine = new MigrationEngine();
        MigrationContext context = newContext("/nop/db-migration/eql-unregistered");

        NopException e = assertThrows(NopException.class, () -> engine.migrate(context));
        // WI18 D4: no ORM runtime means the eql change is rejected at plan time
        assertEquals(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(), e.getErrorCode(),
            "eql must be a known-but-unavailable change type, not an unknown one and not a silent skip");
    }

    @Test
    void testDbTypeFilterFailsLoudlyOnUnregisteredNestedChange() {
        DbTypeFilterChange filter = new DbTypeFilterChange();
        filter.setId("f1");
        filter.setType("dbTypeFilter");
        filter.setDbTypes(Set.of("h2"));
        CreateTableChange nested = new CreateTableChange();
        nested.setId("n1");
        nested.setType("notARegisteredChange");
        filter.setChanges(List.of(nested));

        MigrationContext context = new MigrationContext();
        context.setDialect(dialect);
        MigrationEngine engine = new MigrationEngine();
        MigrationRenderer renderer = new MigrationRenderer(engine.getHandlerRegistry(), context, dialect);

        NopException e = assertThrows(NopException.class, () -> renderer.render(filter, "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_DB_TYPE_FILTER_NESTED_CHANGE.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testViewEqlBodyWithoutOrmRuntimeFailsLoudlyAtPlanTime() {
        CreateViewChange view = new CreateViewChange();
        view.setId("v1");
        view.setName("v_test");
        view.setBody("select id from t");

        MigrationContext context = new MigrationContext();
        context.setDialect(dialect);
        // WI18 D4: no ORM runtime - the EQL view body is rejected at plan time
        // with the shared typed error, never a raw SQL fallback
        NopException e = assertThrows(NopException.class,
            () -> new CreateViewExecutor().execute(view, context, dialect));
        assertEquals(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(), e.getErrorCode());
    }

    private DbMigrationModel load(String path, MigrationParseMode mode) {
        return scanner.loadMigration(VirtualFileSystem.instance().getResource(path), mode);
    }

    private void assertStrictRejected(String path, String errorCode) {
        NopException e = assertThrows(NopException.class, () -> load(path, MigrationParseMode.STRICT));
        assertEquals(errorCode, e.getErrorCode());
    }

    private void assertInvalidEql(String path) {
        NopException e = assertThrows(NopException.class, () -> load(path, MigrationParseMode.STRICT));
        assertEquals(ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(), e.getErrorCode(), path);
    }

    private MigrationContext newContext(String path) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setMigrationPaths(Collections.singletonList(path));
        context.setFailFast(true);
        // fixture migrations deliberately use the <sql> escape hatch
        context.setSqlEscapeHatchPolicy(io.nop.db.migration.SqlEscapeHatchPolicy.ALLOW);
        return context;
    }

    private DbChangeModel change(DbMigrationModel model, String id) {
        for (DbChangeModel change : model.getChangeset()) {
            if (id.equals(change.getId())) {
                return change;
            }
        }
        throw new AssertionError("change not found: " + id);
    }

    private ColumnDefinition column(CreateTableChange table, String name) {
        for (ColumnDefinition column : table.getColumns()) {
            if (name.equals(column.getName())) {
                return column;
            }
        }
        throw new AssertionError("column not found: " + name);
    }
}
