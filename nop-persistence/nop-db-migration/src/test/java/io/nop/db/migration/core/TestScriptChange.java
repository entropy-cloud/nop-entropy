/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.eval.IEvalAction;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.ScriptDryRun;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.EscapeHatchSource;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.model.CustomChange;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.ScriptChange;
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.Test;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CUSTOM_CHANGE_FORBIDDEN_IN_STRICT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * WI23 Phase 1: the {@code <script>} change contract surface.
 *
 * <p>Phase 1 pins the parse/render skeleton: the xdef element loads, the STRICT
 * mode rejects {@code customChange} with the dedicated typed error while the
 * LEGACY mode keeps resolving it, and the script change renders to the
 * SCRIPT-source escape-hatch statement. Execution semantics (dry-run, ledger,
 * compensate) land in Phase 2 and are not asserted here.</p>
 */
class TestScriptChange extends AbstractMigrationTestCase {

    private static final String V2_CONTRACT = "/nop/db-migration/v2-contract"
            + "/V2.0.0__v2_all_elements.migration.xml";

    private final MigrationFileScanner scanner = new MigrationFileScanner();

    private MigrationRenderer renderer(MigrationContext context) {
        MigrationEngine engine = new MigrationEngine();
        return new MigrationRenderer(engine.getHandlerRegistry(), context, dialect);
    }

    private MigrationContext renderContext(MigrationParseMode mode) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setParseMode(mode);
        return context;
    }

    private ScriptChange script() {
        ScriptChange change = new ScriptChange();
        change.setId("sc-test");
        change.setType(ChangeTypes.SCRIPT);
        change.setBody(compileXpl("null"));
        return change;
    }

    // ---- STRICT rejects the legacy escape-hatch form --------------------

    @Test
    void testStrictRejectsCustomChangeWithTypedError() {
        CustomChange change = new CustomChange();
        change.setId("cc-legacy");
        change.setType(ChangeTypes.CUSTOM_CHANGE);
        change.setImplementation(compileXpl("null"));

        NopException error = assertThrows(NopException.class,
                () -> renderer(renderContext(MigrationParseMode.STRICT)).render(change, "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_CUSTOM_CHANGE_FORBIDDEN_IN_STRICT.getErrorCode(),
                error.getErrorCode());
        assertEquals("cc-legacy", error.getParam(ARG_CHANGE_ID));
    }

    @Test
    void testStrictRejectsCustomChangeEvenWithoutImplementation() {
        // the D1 rejection precedes the implementation-required check
        CustomChange change = new CustomChange();
        change.setId("cc-empty");
        change.setType(ChangeTypes.CUSTOM_CHANGE);

        NopException error = assertThrows(NopException.class,
                () -> renderer(renderContext(MigrationParseMode.STRICT)).render(change, "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_CUSTOM_CHANGE_FORBIDDEN_IN_STRICT.getErrorCode(),
                error.getErrorCode());
    }

    @Test
    void testLegacyModeStillResolvesCustomChange() {
        CustomChange change = new CustomChange();
        change.setId("cc-legacy-ok");
        change.setType(ChangeTypes.CUSTOM_CHANGE);
        change.setImplementation(compileXpl("null"));

        MigrationStatement statement = renderer(renderContext(MigrationParseMode.LEGACY))
                .render(change, "1.0.0", 0).get(0);
        assertEquals(MigrationStatementKind.ESCAPE_HATCH, statement.getKind());
    }

    // ---- the script change itself ---------------------------------------

    @Test
    void testScriptFixtureParsesUnderStrictWithDefaults() {
        DbMigrationModel model = scanner.loadMigration(
                VirtualFileSystem.instance().getResource(V2_CONTRACT), MigrationParseMode.STRICT);
        ScriptChange script = (ScriptChange) model.getChangeset().stream()
                .filter(c -> "sc1".equals(c.getId())).findFirst().orElseThrow();
        assertNotNull(script.getBody(), "the script body must parse to an xpl action");
        // WI23 decision C: the compiled body location points back at the migration file
        io.nop.api.core.util.ISourceLocationGetter located =
                (io.nop.api.core.util.ISourceLocationGetter) script.getBody();
        assertEquals("V2.0.0__v2_all_elements.migration.xml",
                located.getLocation().getPath().replaceFirst(".*/", ""),
                "the compiled body location names the migration file");
        assertEquals(ScriptDryRun.SKIP, ScriptDryRun.effective(script.getDryRun()),
                "dryRun defaults to skip (D3)");
    }

    @Test
    void testScriptRendersToTheScriptSourceEscapeHatch() {
        MigrationStatement statement = renderer(renderContext(MigrationParseMode.STRICT))
                .render(script(), "1.0.0", 0).get(0);
        assertEquals(MigrationStatementKind.ESCAPE_HATCH, statement.getKind());
        assertEquals(EscapeHatchSource.SCRIPT,
                ((io.nop.db.migration.api.EscapeHatchStatement) statement).getSource());
    }

    @Test
    void testScriptWithoutBodyIsTypedFieldRequired() {
        ScriptChange change = new ScriptChange();
        change.setId("sc-empty");
        change.setType(ChangeTypes.SCRIPT);

        NopException error = assertThrows(NopException.class,
                () -> renderer(renderContext(MigrationParseMode.STRICT)).render(change, "1.0.0", 0));
        assertEquals(ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED.getErrorCode(), error.getErrorCode());
    }

    private static IEvalAction compileXpl(String source) {
        // mirrors the migration parser: XPL bodies are compiled with unregistered
        // scope variables allowed, so 'sdk' resolves dynamically at runtime
        io.nop.xlang.api.XLangCompileTool tool =
                io.nop.xlang.api.XLang.newCompileTool().allowUnregisteredScopeVar(true);
        return tool.compileFullExpr(io.nop.api.core.util.SourceLocation.fromPath("script-test.xpl"),
                source);
    }
}
