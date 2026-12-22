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
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.EscapeHatchSource;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DbTypeFilterChange;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.model.UpdateColumnModel;
import io.nop.db.migration.model.UpdateDataChange;
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_ESCAPE_HATCH_FORBIDDEN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code sql-escape-hatch} policy (D9/D14): forbid is the default and is a
 * typed plan-time failure; an explicit allow renders the unsafe statement.
 *
 * <p>The fixture inventory is pinned: every migration fixture that carries a
 * {@code <sql>} change must still render under an explicit allow.</p>
 */
class TestSqlEscapeHatchPolicy extends AbstractMigrationTestCase {

    private static final String MIGRATION_ROOT = "src/test/resources/_vfs/nop/db-migration";

    /**
     * Fixtures that are intentionally invalid and can not be loaded as a
     * migration (their own tests assert the parse failure).
     */
    private static final Set<String> UNLOADABLE = Set.of(
            "/nop/db-migration/legacy-elements/sql_empty_reason.migration.xml",
            "/nop/db-migration/legacy-elements/sql_no_reason.migration.xml",
            "/nop/db-migration/legacy-elements/type_mismatch.migration.xml",
            "/nop/db-migration/checksum/identity/version-mismatch/V2.0.0__declared_other.migration.xml",
            "/nop/db-migration/checksum/identity/repeatable-description-mismatch/R__repeatable_ok.migration.xml",
            "/nop/db-migration/checksum/identity/repeatable-version-mismatch/R__repeatable_ok.migration.xml");

    private MigrationEngine engine;
    private MigrationContext context;
    private MigrationRenderer renderer;
    private MigrationFileScanner scanner;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        renderer = new MigrationRenderer(engine.getHandlerRegistry(), context, dialect);
        scanner = new MigrationFileScanner();
    }

    @Test
    void testSqlEscapeHatchIsForbiddenByDefault() {
        SqlChange change = sql("forbidden-1");
        NopException error = assertThrows(NopException.class,
                () -> renderer.render(change, "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_SQL_ESCAPE_HATCH_FORBIDDEN.getErrorCode(), error.getErrorCode());
        assertEquals("forbidden-1", error.getParam(ARG_CHANGE_ID));
    }

    @Test
    void testExplicitAllowRendersTheUnsafeStatement() {
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        SqlChange change = sql("allowed-1");
        change.setSplitStatements(true);

        List<MigrationStatement> statements = renderer.render(change, "1.0.0", 0);

        assertEquals(1, statements.size());
        EscapeHatchStatement statement = (EscapeHatchStatement) statements.get(0);
        assertEquals(EscapeHatchSource.SQL, statement.getSource());
        assertTrue(statement.isUnsafe());
        assertTrue(statement.isMultiStatement());
    }

    @Test
    void testLegacyWhereIsAlsoGatedByThePolicy() {
        context.setParseMode(MigrationParseMode.LEGACY);
        UpdateDataChange update = new UpdateDataChange();
        update.setId("legacy-where-1");
        update.setType("updateData");
        update.setTableName("t_data");
        UpdateColumnModel column = new UpdateColumnModel();
        column.setName("name");
        column.setValue("x");
        update.setColumns(List.of(column));
        update.setWhere("id = 1");

        NopException error = assertThrows(NopException.class,
                () -> renderer.render(update, "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_SQL_ESCAPE_HATCH_FORBIDDEN.getErrorCode(), error.getErrorCode());

        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        MigrationStatement statement = renderer.render(update, "1.0.0", 0).get(0);
        assertTrue(((io.nop.db.migration.api.DmlStatement) statement).isUnsafeLegacyWhere());
    }

    @Test
    void testEverySqlFixtureRendersUnderExplicitAllow() throws Exception {
        Set<String> fixturePaths = fixturePathsContainingSql();
        assertEquals(17, fixturePaths.size(),
                "the <sql> fixture inventory is pinned; update it deliberately: " + fixturePaths);

        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        int rendered = 0;
        for (String path : fixturePaths) {
            DbMigrationModel migration;
            try {
                migration = scanner.loadMigration(
                        VirtualFileSystem.instance().getResource(path), MigrationParseMode.LEGACY);
            } catch (NopException e) {
                assertTrue(UNLOADABLE.contains(path),
                        path + " became unloadable: " + e.getErrorCode());
                continue;
            }
            for (DbChangeModel change : flatten(migration.getChangeset())) {
                if (!(change instanceof SqlChange)) {
                    continue;
                }
                List<MigrationStatement> statements = renderer.render(change, migration.getVersion(), 0);
                assertFalse(statements.isEmpty(), path + " rendered an empty <sql> change");
                assertEquals(EscapeHatchSource.SQL,
                        ((EscapeHatchStatement) statements.get(0)).getSource(), path);
                rendered++;
            }
        }
        assertEquals(16, rendered,
                "the pinned fixture inventory renders exactly sixteen <sql> changes "
                        + "(six fixture files are intentionally unloadable)");
    }

    private static List<DbChangeModel> flatten(List<DbChangeModel> changes) {
        List<DbChangeModel> result = new ArrayList<>();
        if (changes == null) {
            return result;
        }
        for (DbChangeModel change : changes) {
            if (change == null) {
                continue;
            }
            result.add(change);
            if (change instanceof DbTypeFilterChange) {
                result.addAll(flatten(((DbTypeFilterChange) change).getChanges()));
            }
        }
        return result;
    }

    private static Set<String> fixturePathsContainingSql() throws Exception {
        Path root = Path.of(MIGRATION_ROOT);
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".migration.xml"))
                    .filter(TestSqlEscapeHatchPolicy::containsSqlElement)
                    .map(path -> "/nop/db-migration/" + root.relativize(path).toString().replace('\\', '/'))
                    .collect(Collectors.toCollection(TreeSet::new));
        }
    }

    private static boolean containsSqlElement(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8).contains("<sql");
        } catch (Exception e) {
            return false;
        }
    }

    private static SqlChange sql(String id) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setReason("test");
        change.setBody("SELECT 1");
        return change;
    }
}
