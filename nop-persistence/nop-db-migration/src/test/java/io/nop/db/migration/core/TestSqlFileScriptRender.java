/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.SourceLocation;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbTypeNames;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.MigrationFileFingerprint;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.api.SqlFileStatement;
import io.nop.db.migration.api.SqlScript;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.model.SqlFileChange;
import io.nop.db.migration.render.MigrationRenderer;
import io.nop.db.migration.render.SqlFileHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_FILE_PATH;
import static io.nop.db.migration.DbMigrationErrors.ARG_LINE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_FILE_INVALID_CONFIG;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SOURCE_FILE_NOT_FOUND;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SOURCE_FILE_PATH_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SOURCE_FILE_READ_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_FILE_EMPTY;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_SCRIPT_MALFORMED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_ESCAPE_HATCH_FORBIDDEN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestSqlFileScriptRender extends AbstractMigrationTestCase {

    private static final String DIR = "/nop/db-migration/v3/sqlfile/";

    // ------------------------------------------------------------------
    // structural parser and offset preservation
    // ------------------------------------------------------------------

    @Test
    void testMalformedQuotesAndBlockCommentsReportTheOpeningLine() {
        assertMalformed("SELECT 1;\nSELECT 'unclosed", 2, "unclosed single");
        assertMalformed("SELECT 1;\nSELECT \"unclosed", 2, "unclosed double");
        assertMalformed("SELECT 1;\nSELECT `unclosed", 2, "unclosed backtick");
        assertMalformed("SELECT 1;\nSELECT [unclosed", 2, "unclosed bracket");
        assertMalformed("SELECT 1;\n/* unclosed", 2, "unclosed block comment");
    }

    private static void assertMalformed(String sql, int line, String detailPart) {
        NopException error = assertThrows(NopException.class,
                () -> MigrationSqlScripts.parse(sql, true, false, "bad-change", "bad.sql"));
        assertEquals(ERR_DB_MIGRATION_SQL_SCRIPT_MALFORMED.getErrorCode(), error.getErrorCode());
        assertEquals(line, error.getParam(ARG_LINE));
        assertEquals("bad-change", error.getParam(ARG_CHANGE_ID));
        assertEquals("bad.sql", error.getParam(ARG_FILE_PATH));
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains(detailPart), error.toString());
    }

    @Test
    @Timeout(20)
    void testQuotedIdentifierOnlySegmentsTerminateAndKeepTheValidatedUnit() {
        for (String sql : List.of("`foo`;", "[foo];")) {
            SqlScript script = MigrationSqlScripts.parse(sql, true, false, "quoted", "inline");
            assertEquals(1, script.getUnits().size(), sql);
            assertEquals(sql.substring(0, sql.length() - 1), script.getUnits().get(0).getSql());
            assertEquals(sql, script.getEffectiveSql());
        }
        SqlScript mixed = MigrationSqlScripts.parse("`foo`; SELECT 1; [bar];", true, false,
                "quoted-mixed", "inline");
        assertEquals(3, mixed.getUnits().size());
        assertEquals("`foo`", mixed.getUnits().get(0).getSql());
        assertEquals("SELECT 1", mixed.getUnits().get(1).getSql());
        assertEquals("[bar]", mixed.getUnits().get(2).getSql());
        MigrationContext context = context(null, DIR + "quoted_identifier_only.sql");
        List<MigrationStatement> fileStatements = renderer(context, dialect).render(
                fileChange("quoted-file", DIR + "quoted_identifier_only.sql", null), "1.0.0", 0);
        assertEquals(1, fileStatements.size());
        assertEquals(MigrationStatementKind.SQL_FILE, fileStatements.get(0).getKind());
        assertEquals("`foo`", ((SqlFileStatement) fileStatements.get(0)).getSql());

        io.nop.db.migration.model.SqlChange inline = new io.nop.db.migration.model.SqlChange();
        inline.setId("quoted-inline");
        inline.setType("sql");
        inline.setBody("`foo`;");
        inline.setReason("quoted identifier termination proof");
        MigrationContext inlineContext = contextForPlan(migration("40.4.0", inline));
        inlineContext.setSqlPreview(true);
        MigrationPlanResult inlinePlan = new MigrationEngine().plan(inlineContext);
        assertEquals(1, inlinePlan.getEntries().get(0).getChanges().get(0).getStatements().size());

    }

    @Test
    @Timeout(10)
    void testInlineStripTruePreviewUsesEffectiveSqlAndKeepsEscapeHatchShape() {
        String body = "--gone\nCREATE TABLE sf_inline_preview (id INT);\n/*gone*/ SELECT 1;";
        SqlChange change = new SqlChange();
        change.setId("in-strip-preview");
        change.setType("sql");
        change.setBody(body);
        change.setReason("strip preview proof");
        change.setStripComments(true);
        MigrationContext context = contextForPlan(migration("1.0.0", change));
        context.setSqlPreview(true);
        MigrationPlanResult result = new MigrationEngine().plan(context);
        MigrationChangePlan planned = result.getEntries().get(0).getChanges().get(0);
        assertEquals(1, planned.getStatements().size());
        MigrationPreviewStatement statement = planned.getStatements().get(0);
        assertEquals(MigrationStatementKind.ESCAPE_HATCH, statement.getKind());
        assertEquals(MigrationSqlScripts.parse(body, true, true, "in-strip-preview", "inline")
                .getEffectiveSql(), statement.getSql());
        assertFalse(statement.getSql().contains("gone"));
        assertEquals(body.chars().filter(ch -> ch == '\n').count(),
                statement.getSql().chars().filter(ch -> ch == '\n').count());
    }

    @Test
    void testSemicolonsInAllSupportedQuotesDoNotSplitAndDoubledQuotesAreEscapes() {
        String sql = "SELECT ';'; SELECT \"a;b\"; SELECT `c;d`; SELECT [e;f];";
        assertEquals(4, MigrationSqlScripts.parse(sql, true, false, "c", "inline").getUnits().size());

        String doubled = "SELECT 'a'';b'; SELECT \"a\"\";b\"; SELECT `a``;b`; SELECT [a]];b];";
        List<SqlScript.Unit> units = MigrationSqlScripts.parse(doubled, true, false, "c", "inline").getUnits();
        assertEquals(4, units.size());
        String[] expected = {"SELECT 'a'';b'", "SELECT \"a\"\";b\"",
                "SELECT `a``;b`", "SELECT [a]];b]"};
        for (int i = 0; i < expected.length; i++) {
            SqlScript.Unit unit = units.get(i);
            assertEquals(expected[i], unit.getSql());
            assertEquals(expected[i], MigrationSqlScripts.parse(doubled, true, false, "c", "inline")
                    .getEffectiveSql().substring(unit.getStartOffset(),
                            unit.getStartOffset() + unit.getSql().length()));
        }
    }

    @Test
    void testSemicolonsInLineAndBlockCommentsDoNotSplitButCommentsRemainByDefault() {
        String sql = "SELECT 1; -- ;\n/* ; */ SELECT 2;";
        SqlScript script = MigrationSqlScripts.parse(sql, true, false, "c", "inline");
        assertEquals(2, script.getUnits().size());
        assertEquals(sql, script.getEffectiveSql());
        assertEquals("SELECT 1", script.getUnits().get(0).getSql());
        assertTrue(script.getUnits().get(1).getSql().contains("-- ;"));
        assertTrue(script.getUnits().get(1).getSql().contains("/* ; */"));
    }

    @Test
    void testStripCommentsPreservesEveryCharacterPositionAndNewline() {
        String sql = "-- outside\nSELECT '-- keep', '/* keep */', \"-- ident\", `-- bt`, [-- br];\n"
                + "/* multi\nline */ SELECT 2;\n";
        SqlScript script = MigrationSqlScripts.parse(sql, true, true, "c", "inline");
        assertEquals(sql.length(), script.getEffectiveSql().length());
        for (int i = 0; i < sql.length(); i++) {
            char before = sql.charAt(i);
            char after = script.getEffectiveSql().charAt(i);
            if (before == '\n' || before == '\r') {
                assertEquals(before, after, "newline at " + i);
            }
        }
        assertFalse(script.getEffectiveSql().contains("outside"));
        assertFalse(script.getEffectiveSql().contains("multi"));
        assertTrue(script.getEffectiveSql().contains("'-- keep'"));
        assertTrue(script.getEffectiveSql().contains("\"-- ident\""));
        assertTrue(script.getEffectiveSql().contains("`-- bt`"));
        assertTrue(script.getEffectiveSql().contains("[-- br]"));

        assertEquals(2, script.getUnits().size());
        assertEquals(2, script.getUnits().get(0).getLine());
        assertEquals(4, script.getUnits().get(1).getLine());
        for (SqlScript.Unit unit : script.getUnits()) {
            assertEquals(unit.getSql(), script.getEffectiveSql()
                    .substring(unit.getStartOffset(), unit.getStartOffset() + unit.getSql().length()));
        }
    }

    @Test
    void testSplitFalseIsOneOpaqueUnitWithTheWholeEffectiveText() {
        String sql = "\nSELECT 1;\n-- comment\nSELECT 2;\n";
        SqlScript raw = MigrationSqlScripts.parse(sql, false, false, "c", "inline");
        assertEquals(1, raw.getUnits().size());
        assertEquals(sql, raw.getUnits().get(0).getSql());
        assertEquals(2, raw.getUnits().get(0).getLine());
        assertEquals(0, raw.getUnits().get(0).getStartOffset());
        assertTrue(raw.getUnits().get(0).isOpaque());

        SqlScript stripped = MigrationSqlScripts.parse(sql, false, true, "c", "inline");
        assertEquals(1, stripped.getUnits().size());
        assertEquals(sql.length(), stripped.getUnits().get(0).getSql().length());
        assertTrue(stripped.getUnits().get(0).getSql().contains("SELECT 1;"));
        assertFalse(stripped.getUnits().get(0).getSql().contains("comment"));
        assertTrue(stripped.getUnits().get(0).isOpaque());
    }

    @Test
    void testCommentOnlySemicolonOnlyAndWhitespaceScriptsHaveNoExecutionUnits() {
        String sql = " \n-- c\n/* b */ ; ;\n";
        assertTrue(MigrationSqlScripts.parse(sql, true, false, "c", "inline").getUnits().isEmpty());
        assertTrue(MigrationSqlScripts.parse(sql, true, true, "c", "inline").getUnits().isEmpty());
        assertTrue(MigrationSqlScripts.parse(sql, false, false, "c", "inline").getUnits().isEmpty());
        assertTrue(MigrationSqlScripts.parse("", true, false, "c", "inline").getUnits().isEmpty());
    }

    @Test
    void testRepeatedSqlAndTrailingWhitespaceOffsetsAreExactAndMonotonic() {
        String sql = "SELECT 2;\n  SELECT 2;\nSELECT 2;\n";
        List<SqlScript.Unit> units = MigrationSqlScripts.parse(sql, true, false, "c", "inline").getUnits();
        assertEquals(3, units.size());
        int cursor = 0;
        for (SqlScript.Unit unit : units) {
            assertEquals(sql.indexOf("SELECT 2", cursor), unit.getStartOffset());
            cursor = unit.getStartOffset() + unit.getSql().length();
            assertEquals(unit.getSql(), sql.substring(unit.getStartOffset(), cursor));
            assertEquals("SELECT 2", unit.getSql().substring(unit.getSql().indexOf("SELECT 2")).trim());
        }
        assertEquals(sql.lastIndexOf("SELECT 2") + "SELECT 2".length(), cursor,
                "splitter ranges end at each part text; trailing whitespace remains in effective SQL");
        assertEquals(sql, MigrationSqlScripts.parse(sql, true, false, "c", "inline").getEffectiveSql());
    }

    @Test
    void testBackslashIsAnOrdinaryCharacterNotAnAlternateQuoteEscape() {
        String sql = "SELECT 'a\\'; SELECT 2;";
        List<SqlScript.Unit> units = MigrationSqlScripts.parse(sql, true, false, "c", "inline").getUnits();
        assertEquals(2, units.size(), "the first quote after the backslash terminates the literal");
        assertTrue(units.get(0).getSql().contains("'a\\'"));
        assertTrue(units.get(1).getSql().contains("SELECT 2"));
    }

    @Test
    void testCrLfLineNumbersAndMultilineLiteralOffsets() {
        String sql = "-- one\r\nSELECT 'a\r\nb';\r\n\r\nSELECT 2;\r\n";
        List<SqlScript.Unit> units = MigrationSqlScripts.parse(sql, true, true, "c", "inline").getUnits();
        assertEquals(2, units.size());
        assertEquals(2, units.get(0).getLine());
        assertEquals(5, units.get(1).getLine());
        for (SqlScript.Unit unit : units) {
            assertEquals(unit.getSql(), MigrationSqlScripts.parse(sql, true, true, "c", "inline")
                    .getEffectiveSql().substring(unit.getStartOffset(),
                    unit.getStartOffset() + unit.getSql().length()));
        }
    }

    // ------------------------------------------------------------------
    // handler: policy, filter, bytes and metrics
    // ------------------------------------------------------------------

    @Test
    void testPolicyIsCheckedBeforePathAndEvenWhenDialectFiltersOutTheChange() {
        MigrationContext context = context(Set.of("mssql"), DIR + "missing.sql");
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.FORBID);
        MigrationRenderer renderer = renderer(context, dialect);
        NopException error = assertThrows(NopException.class,
                () -> renderer.render(fileChange("policy", DIR + "missing.sql", Set.of("mssql")),
                        "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_SQL_ESCAPE_HATCH_FORBIDDEN.getErrorCode(), error.getErrorCode());
        assertNull(context.getChangeMetrics().getSourceBytes());
    }

    @Test
    void testBlankFilterElementIsInvalidConfigAndBlankPathIsInvalidPath() {
        MigrationContext context = context(null, DIR + "filtered.sql");
        NopException filterError = assertThrows(NopException.class, () -> renderer(context, dialect)
                .render(fileChange("blank-filter", DIR + "filtered.sql", Set.of("h2", " ")), "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_SQL_FILE_INVALID_CONFIG.getErrorCode(),
                filterError.getErrorCode());

        NopException pathError = assertThrows(NopException.class, () -> renderer(context, dialect)
                .render(fileChange("blank-path", " ", null), "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_SOURCE_FILE_PATH_INVALID.getErrorCode(), pathError.getErrorCode());
        assertNull(context.getChangeMetrics().getSourceBytes());
    }

    @Test
    void testDialectFilterNormalizesCaseAndSqlserverAlias() {
        IDialect named = namedDialect("mssql");
        MigrationContext context = context(Set.of(" SQLSERVER "), DIR + "filtered.sql");
        List<MigrationStatement> statements = renderer(context, named).render(
                fileChange("alias", DIR + "filtered.sql", Set.of(" SQLSERVER ")), "1.0.0", 0);
        assertEquals(1, statements.size());
        assertEquals("mssql", DbTypeNames.currentDbType(named));

        MigrationContext other = context(Set.of("postgresql"), DIR + "filtered.sql");
        assertTrue(renderer(other, dialect).render(
                fileChange("other", DIR + "filtered.sql", Set.of("postgresql")), "1.0.0", 0).isEmpty());
    }

    @Test
    void testFilteredChangeStillReadsValidatesFingerprintsAndReportsBytesButHasZeroStatements()
            throws Exception {
        MigrationContext context = context(Set.of("mssql"), DIR + "filtered.sql");
        List<MigrationStatement> statements = renderer(context, dialect).render(
                fileChange("filtered", DIR + "filtered.sql", Set.of("mssql")), "1.0.0", 0);
        assertTrue(statements.isEmpty());
        byte[] raw = Files.readAllBytes(Path.of("src/test/resources/_vfs" + DIR + "filtered.sql"));
        assertEquals((long) raw.length, context.getChangeMetrics().getSourceBytes());
        MigrationFileFingerprint fingerprint = context.getVerifiedSourceFingerprint();
        assertNotNull(fingerprint);
        assertEquals(0L, fingerprint.getRowCount(), "filtered execution units are zero");
        assertEquals(sha256(raw), fingerprint.getChecksum());
        assertEquals(DIR + "filtered.sql", context.getVerifiedSourceResourcePath());
        assertEquals((long) raw.length, fingerprint.getByteCount());

        MigrationContext malformedContext = context(Set.of("mssql"), DIR + "unclosed.sql");
        NopException malformed = assertThrows(NopException.class, () -> renderer(malformedContext, dialect)
                .render(fileChange("filtered-bad", DIR + "unclosed.sql", Set.of("mssql")), "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_SQL_SCRIPT_MALFORMED.getErrorCode(), malformed.getErrorCode());

        MigrationContext missingContext = context(Set.of("mssql"), DIR + "missing.sql");
        NopException missing = assertThrows(NopException.class, () -> renderer(missingContext, dialect)
                .render(fileChange("filtered-missing", DIR + "missing.sql", Set.of("mssql")), "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_SOURCE_FILE_NOT_FOUND.getErrorCode(), missing.getErrorCode());
    }

    @Test
    void testStrictUtf8BomAndRawByteFingerprintContract() throws Exception {
        MigrationContext bomContext = context(null, DIR + "bom.sql");
        List<MigrationStatement> bomStatements = renderer(bomContext, dialect).render(
                fileChange("bom", DIR + "bom.sql", null), "1.0.0", 0);
        assertEquals(1, bomStatements.size());
        SqlFileStatement bom = (SqlFileStatement) bomStatements.get(0);
        assertFalse(bom.getSql().startsWith("\uFEFF"), "exactly one leading BOM is removed");
        assertEquals("CREATE TABLE sf_bom (id INT)", bom.getSql().trim());
        byte[] bomBytes = Files.readAllBytes(Path.of("src/test/resources/_vfs" + DIR + "bom.sql"));
        assertEquals(sha256(bomBytes), bom.getFingerprint().getChecksum());
        assertEquals((long) bomBytes.length, bom.getFingerprint().getByteCount());
        assertEquals((long) bomBytes.length, bomContext.getChangeMetrics().getSourceBytes());

        MigrationContext doubleBomContext = context(null, DIR + "bom_only.sql");
        SqlFileStatement doubleBom = (SqlFileStatement) renderer(doubleBomContext, dialect)
                .render(fileChange("double-bom", DIR + "bom_only.sql", null), "1.0.0", 0).get(0);
        assertTrue(doubleBom.getSql().startsWith("\uFEFF"),
                "only the first BOM is consumed, not an arbitrary number of them");

        MigrationContext invalidContext = context(null, DIR + "invalid_utf8.sql");
        NopException invalid = assertThrows(NopException.class, () -> renderer(invalidContext, dialect)
                .render(fileChange("invalid-utf8", DIR + "invalid_utf8.sql", null), "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_SOURCE_FILE_READ_FAILED.getErrorCode(), invalid.getErrorCode());
        assertTrue(String.valueOf(invalid.getParam(ARG_DETAIL)).contains("invalid UTF-8"));
        byte[] invalidBytes = Files.readAllBytes(Path.of("src/test/resources/_vfs" + DIR + "invalid_utf8.sql"));
        assertEquals((long) invalidBytes.length, invalidContext.getChangeMetrics().getSourceBytes());
    }

    @Test
    void testMissingReadMalformedEmptyFailuresWithSourceBytesOnlyAfterTheBytesExist() throws Exception {
        MigrationContext missing = context(null, DIR + "does-not-exist.sql");
        NopException missingError = assertThrows(NopException.class, () -> renderer(missing, dialect)
                .render(fileChange("missing", DIR + "does-not-exist.sql", null), "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_SOURCE_FILE_NOT_FOUND.getErrorCode(), missingError.getErrorCode());
        assertNull(missing.getChangeMetrics().getSourceBytes());

        MigrationContext directory = context(null, DIR);
        NopException dirError = assertThrows(NopException.class, () -> renderer(directory, dialect)
                .render(fileChange("directory", DIR, null), "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_SOURCE_FILE_PATH_INVALID.getErrorCode(), dirError.getErrorCode());
        assertNull(directory.getChangeMetrics().getSourceBytes());

        MigrationContext malformed = context(null, DIR + "unclosed.sql");
        NopException malformedError = assertThrows(NopException.class, () -> renderer(malformed, dialect)
                .render(fileChange("malformed", DIR + "unclosed.sql", null), "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_SQL_SCRIPT_MALFORMED.getErrorCode(), malformedError.getErrorCode());
        assertEquals(Files.size(Path.of("src/test/resources/_vfs" + DIR + "unclosed.sql")),
                malformed.getChangeMetrics().getSourceBytes());

        MigrationContext empty = context(null, DIR + "comments_only.sql");
        NopException emptyError = assertThrows(NopException.class, () -> renderer(empty, dialect)
                .render(fileChange("empty", DIR + "comments_only.sql", null), "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_SQL_FILE_EMPTY.getErrorCode(), emptyError.getErrorCode());
        assertEquals(Files.size(Path.of("src/test/resources/_vfs" + DIR + "comments_only.sql")),
                empty.getChangeMetrics().getSourceBytes());
    }

    @Test
    void testRenderedStatementsCarryRawFingerprintLocationsAndOneBasedLines() throws Exception {
        MigrationContext context = context(null, DIR + "valid_two.sql");
        List<MigrationStatement> statements = renderer(context, dialect).render(
                fileChange("valid", DIR + "valid_two.sql", null), "1.0.0", 0);
        assertEquals(3, statements.size());
        byte[] raw = Files.readAllBytes(Path.of("src/test/resources/_vfs" + DIR + "valid_two.sql"));
        String checksum = sha256(raw);
        int[] lines = {2, 4, 5};
        for (int i = 0; i < statements.size(); i++) {
            SqlFileStatement statement = (SqlFileStatement) statements.get(i);
            assertEquals(DIR + "valid_two.sql", statement.getResourcePath());
            assertEquals(lines[i], statement.getLine());
            assertEquals("change:valid -> " + DIR + "valid_two.sql:" + lines[i],
                    statement.getSourceLocation());
            assertEquals(checksum, statement.getFingerprint().getChecksum());
            assertEquals(3L, statement.getFingerprint().getRowCount());
            assertEquals((long) raw.length, statement.getFingerprint().getByteCount());
            assertEquals("SHA-256", statement.getFingerprint().getAlgorithm());
            assertEquals(i, statement.getStatementIndex());
        }
        assertEquals((long) raw.length, context.getChangeMetrics().getSourceBytes());
        assertEquals(statements.get(0).hashCode(), statements.get(1).hashCode());
    }

    @Test
    void testRelativeToMigrationFileUsesTheContainingMigrationDirectory() {
        SqlFileChange change = fileChange("relative", "sqlfile/filtered.sql", null);
        change.setRelativeToMigrationFile(true);
        change.setLocation(SourceLocation.fromPath("/nop/db-migration/v3/migration.xml"));
        MigrationContext context = context(null, null);
        List<MigrationStatement> statements = renderer(context, dialect).render(change, "1.0.0", 0);
        assertEquals(1, statements.size());
        assertEquals(DIR + "filtered.sql", ((SqlFileStatement) statements.get(0)).getResourcePath());

        change.setLocation(null);
        NopException error = assertThrows(NopException.class,
                () -> renderer(context, dialect).render(change, "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_SOURCE_FILE_PATH_INVALID.getErrorCode(), error.getErrorCode());
    }

    @Test
    void testCurrentFingerprintRereadsAndRefusesInvalidContentAfterARender() throws Exception {
        String name = "mutable-render-" + UUID.randomUUID().toString().replace("-", "") + ".sql";
        String path = DIR + name;
        writeTempSql(name, "CREATE TABLE sf_mut (id INT);\n");
        try {
            MigrationContext context = context(null, path);
            SqlFileChange change = fileChange("mut", path, null);
            renderer(context, dialect).render(change, "1.0.0", 0);
            MigrationFileFingerprint first = context.getVerifiedSourceFingerprint();
            assertEquals(first, new io.nop.db.migration.render.SqlFileHandler()
                    .currentFingerprint(change, context));

            writeTempSql(name, "CREATE TABLE sf_mut (id INT);\nSELECT 'unterminated");
            NopException malformed = assertThrows(NopException.class,
                    () -> new io.nop.db.migration.render.SqlFileHandler()
                            .currentFingerprint(change, context));
            assertEquals(ERR_DB_MIGRATION_SQL_SCRIPT_MALFORMED.getErrorCode(), malformed.getErrorCode());

            writeTempSqlBytes(name, new byte[]{'S', (byte) 0xff});
            VirtualFileSystem.instance().refresh(false);
            NopException invalid = assertThrows(NopException.class,
                    () -> new io.nop.db.migration.render.SqlFileHandler()
                            .currentFingerprint(change, context));
            assertEquals(ERR_DB_MIGRATION_SOURCE_FILE_READ_FAILED.getErrorCode(), invalid.getErrorCode());
        } finally {
            deleteTempSql(name);
        }
    }

    // ------------------------------------------------------------------
    // preview shape and text
    // ------------------------------------------------------------------

    @Test
    void testPreviewStatementHasTheExactSqlFileJsonShapeAndSequentialCursor() {
        DbMigrationModel migration = migration("1.0.0", fileChange("valid", DIR + "valid_two.sql", null));
        MigrationContext context = contextForPlan(migration);
        context.setSqlPreview(true);
        MigrationPlanResult result = new MigrationEngine().plan(context);
        MigrationChangePlan change = result.getEntries().get(0).getChanges().get(0);
        assertEquals(3, change.getStatements().size());
        for (int i = 0; i < 3; i++) {
            MigrationPreviewStatement statement = change.getStatements().get(i);
            assertEquals(MigrationStatementKind.SQL_FILE, statement.getKind());
            Map<String, Object> json = statement.toJsonMap();
            assertEquals(List.of("kind", "sql", "unsafe", "resourcePath", "line", "sourceLocation"),
                    new ArrayList<>(json.keySet()));
            assertEquals("SQL_FILE", json.get("kind"));
            assertTrue((Boolean) json.get("unsafe"));
            assertEquals(DIR + "valid_two.sql", json.get("resourcePath"));
            int expectedLine = i == 0 ? 2 : (i == 1 ? 4 : 5);
            assertEquals(expectedLine, json.get("line"));
            assertEquals("change:valid -> " + DIR + "valid_two.sql:"
                    + expectedLine, json.get("sourceLocation"));
            assertTrue(String.valueOf(json.get("sql")).trim().length() > 0);
        }
    }

    @Test
    void testPreviewTextSourcePrefixAndLinesAfterCommentsCrLfAndBom() {
        DbMigrationModel migration = migration("1.0.0", fileChange("valid", DIR + "valid_two.sql", null));
        MigrationContext context = contextForPlan(migration);
        context.setSqlPreview(true);
        String text = new MigrationEngine().plan(context).toSqlText(MigrationSqlPreview.MODE_PLAN);
        assertTrue(text.contains("-- sqlFile source: change:valid -> " + DIR + "valid_two.sql:2\n"),
                text);
        assertTrue(text.contains("-- sqlFile source: change:valid -> " + DIR + "valid_two.sql:4\n"),
                text);
        assertTrue(text.contains("-- sqlFile source: change:valid -> " + DIR + "valid_two.sql:5\n"),
                text);

        DbMigrationModel bom = migration("1.1.0", fileChange("bom", DIR + "bom.sql", null));
        MigrationContext bomContext = contextForPlan(bom);
        bomContext.setSqlPreview(true);
        String bomText = new MigrationEngine().plan(bomContext).toSqlText(MigrationSqlPreview.MODE_PLAN);
        assertTrue(bomText.contains("-- sqlFile source: change:bom -> " + DIR + "bom.sql:1\n"),
                bomText);
        assertFalse(bomText.contains("\uFEFFCREATE TABLE sf_bom"), bomText);
    }

    @Test
    void testPreviewSameLineAndFilteredZeroStatements() {
        DbMigrationModel migration = migration("1.0.0", fileChange("same", DIR + "same_line.sql", null));
        MigrationContext context = contextForPlan(migration);
        context.setSqlPreview(true);
        MigrationPlanResult result = new MigrationEngine().plan(context);
        MigrationChangePlan change = result.getEntries().get(0).getChanges().get(0);
        assertEquals(2, change.getStatements().size());
        assertEquals(1, change.getStatements().get(0).getLine());
        assertEquals(1, change.getStatements().get(1).getLine());

        DbMigrationModel filtered = migration("1.0.0", fileChange("filtered",
                DIR + "filtered.sql", Set.of("mssql")));
        MigrationContext filteredContext = contextForPlan(filtered);
        filteredContext.setSqlPreview(true);
        String text = new MigrationEngine().plan(filteredContext)
                .toSqlText(MigrationSqlPreview.MODE_PLAN);
        assertFalse(text.contains("-- sqlFile source:"), "a filtered change has zero statements");
        assertTrue(text.contains("statements=0"), text);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static String joinUnits(List<SqlScript.Unit> units) {
        StringBuilder out = new StringBuilder();
        for (SqlScript.Unit unit : units) {
            out.append(unit.getSql());
        }
        return out.toString();
    }

    private MigrationContext context(Set<String> filter, String path) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setChangeMetrics(new MigrationChangeMetrics());
        return context;
    }

    private MigrationContext contextForPlan(DbMigrationModel migration) {
        MigrationContext context = context(null, null);
        context.setMigrations(new ArrayList<>(List.of(migration)));
        return context;
    }

    private MigrationRenderer renderer(MigrationContext context, IDialect dialect) {
        MigrationHandlerRegistry registry = new MigrationHandlerRegistry();
        registry.register(new SqlFileHandler());
        return new MigrationRenderer(registry, context, dialect);
    }

    private SqlFileChange fileChange(String id, String path, Set<String> filter) {
        SqlFileChange change = new SqlFileChange();
        change.setId(id);
        change.setType("sqlFile");
        change.setPath(path.startsWith("/") ? path.substring(1) : path);
        change.setDbTypeFilter(filter == null ? null : new java.util.LinkedHashSet<>(filter));
        return change;
    }

    private DbMigrationModel migration(String version, DbChangeModel change) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("sqlFile test");
        migration.setChangeset(new ArrayList<>(List.of(change)));
        return migration;
    }

    private static IDialect namedDialect(String name) {
        IDialect h2 = io.nop.dao.dialect.DialectManager.instance().getDialect("h2");
        return (IDialect) Proxy.newProxyInstance(IDialect.class.getClassLoader(),
                new Class[]{IDialect.class}, (proxy, method, args) -> {
                    if ("getName".equals(method.getName())) {
                        return name;
                    }
                    try {
                        return method.invoke(h2, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static void writeTempSql(String name, String content) throws Exception {
        writeTempSqlBytes(name, content.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeTempSqlBytes(String name, byte[] bytes) throws Exception {
        for (Path path : fixturePaths(name)) {
            Files.createDirectories(path.getParent());
            Files.write(path, bytes);
        }
        VirtualFileSystem.instance().refresh(false);
    }

    private static void deleteTempSql(String name) throws Exception {
        for (Path path : fixturePaths(name)) {
            Files.deleteIfExists(path);
        }
        VirtualFileSystem.instance().refresh(false);
    }

    private static List<Path> fixturePaths(String name) {
        return List.of(Path.of("src/test/resources/_vfs" + DIR + name),
                Path.of("target/test-classes/_vfs" + DIR + name));
    }
}
