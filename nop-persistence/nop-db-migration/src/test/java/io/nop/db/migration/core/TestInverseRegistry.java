/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.InverseChangeContext;
import io.nop.db.migration.api.InverseEvidence;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DeleteDataChange;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropIndexChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.DropViewChange;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.model.ScriptChange;
import io.nop.core.lang.eval.IEvalAction;
import io.nop.core.lang.sql.SQL;
import io.nop.core.reflect.IClassModel;
import io.nop.core.reflect.ReflectionManager;
import io.nop.xlang.api.XLang;
import io.nop.xlang.api.XLangCompileTool;
import io.nop.xlang.ast.definition.ImportClassDefinition;
import io.nop.db.migration.model.UpdateDataChange;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_REASON;
import static io.nop.db.migration.DbMigrationErrors.ARG_REQUIRED_EVIDENCE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVERSE_NOT_GENERATABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The inverse registry contract (plan Phase 1, D1/D3):
 *
 * <ul>
 *   <li>the registry is the inverse-generation view of the handler table: no second map;</li>
 *   <li>{@code IMPOSSIBLE} ⇔ no inverse type ⇔ no generator, and a reversible handler must
 *       provide a generator whose type equals its declaration;</li>
 *   <li>every one of the 18 types has an explicit decision: a generated change or a typed
 *       rejection with a reason and the required evidence (never null / empty);</li>
 *   <li>generated ids are deterministic ({@code inv:<forwardId>}).</li>
 * </ul>
 */
class TestInverseRegistry {

    private final MigrationEngine engine = new MigrationEngine();
    private final MigrationHandlerRegistry registry = engine.getHandlerRegistry();

    // ------------------------------------------------------------------
    // the 18-type matrix
    // ------------------------------------------------------------------

    @Test
    void testEveryChangeTypeHasAnExplicitInverseDecision() {
        Set<String> covered = new LinkedHashSet<>();
        for (String changeType : ChangeTypes.ALL) {
            covered.add(changeType);
            IMigrationChangeHandler handler = registry.get(changeType);
            assertNotNull(handler, changeType);
            ChangeDeclarations declarations = handler.getDeclarations();
            IInverseChangeGenerator generator = handler.getInverseGenerator();
            boolean impossible = declarations.getReversibility() == Reversibility.IMPOSSIBLE;

            assertEquals(impossible, !declarations.hasInverse(),
                    changeType + ": IMPOSSIBLE ⇔ no inverse type");
            assertEquals(impossible, generator == null,
                    changeType + ": IMPOSSIBLE ⇔ no inverse generator");

            if (impossible) {
                continue;
            }
            DbChangeModel forward = representative(changeType);
            DbChangeModel inverse;
            try {
                inverse = generator.generate(context(forward));
            } catch (NopException rejection) {
                // an explicit typed decision is a valid outcome: it names why and what is missing
                assertEquals(ERR_DB_MIGRATION_INVERSE_NOT_GENERATABLE.getErrorCode(),
                        rejection.getErrorCode(), changeType);
                assertEquals(forward.getId(), rejection.getParam(ARG_CHANGE_ID), changeType);
                assertNotNull(rejection.getParam(ARG_REASON), changeType);
                assertNotNull(rejection.getParam(ARG_REQUIRED_EVIDENCE), changeType);
                continue;
            }
            assertNotNull(inverse, changeType + ": a generator never returns null");
            assertEquals(declarations.getInverseChangeType(), inverse.getType(),
                    changeType + ": the generated type is the declared type");
            assertEquals("inv:" + forward.getId(), inverse.getId(),
                    changeType + ": the generated id is deterministic");
        }
        assertEquals(ChangeTypes.ALL, covered, "the matrix covers exactly the eighteen types");
    }

    // ------------------------------------------------------------------
    // EXACT properties
    // ------------------------------------------------------------------

    @Test
    void testRenameTableInverseSwapsTheNames() {
        RenameTableChange forward = new RenameTableChange();
        forward.setId("f-rename-table");
        forward.setType(ChangeTypes.RENAME_TABLE);
        forward.setSchemaName("s1");
        forward.setOldTableName("old_t");
        forward.setNewTableName("new_t");

        RenameTableChange inverse = (RenameTableChange) generate(ChangeTypes.RENAME_TABLE, forward);

        assertEquals(ChangeTypes.RENAME_TABLE, inverse.getType());
        assertEquals("inv:f-rename-table", inverse.getId());
        assertEquals("s1", inverse.getSchemaName());
        assertEquals("new_t", inverse.getOldTableName());
        assertEquals("old_t", inverse.getNewTableName());
    }

    @Test
    void testRenameColumnInverseSwapsTheNames() {
        RenameColumnChange forward = new RenameColumnChange();
        forward.setId("f-rename-column");
        forward.setType(ChangeTypes.RENAME_COLUMN);
        forward.setSchemaName("s1");
        forward.setTableName("t1");
        forward.setColumnName("old_c");
        forward.setNewColumnName("new_c");

        RenameColumnChange inverse = (RenameColumnChange) generate(ChangeTypes.RENAME_COLUMN, forward);

        assertEquals(ChangeTypes.RENAME_COLUMN, inverse.getType());
        assertEquals("inv:f-rename-column", inverse.getId());
        assertEquals("s1", inverse.getSchemaName());
        assertEquals("t1", inverse.getTableName());
        assertEquals("new_c", inverse.getColumnName());
        assertEquals("old_c", inverse.getNewColumnName());
    }

    @Test
    void testCreateIndexInverseIsDropIndexOfTheSameIndex() {
        CreateIndexChange forward = new CreateIndexChange();
        forward.setId("f-create-index");
        forward.setType(ChangeTypes.CREATE_INDEX);
        forward.setSchemaName("s1");
        forward.setTableName("t1");
        forward.setName("idx_t1");

        DropIndexChange inverse = (DropIndexChange) generate(ChangeTypes.CREATE_INDEX, forward);

        assertEquals(ChangeTypes.DROP_INDEX, inverse.getType());
        assertEquals("inv:f-create-index", inverse.getId());
        assertEquals("s1", inverse.getSchemaName());
        assertEquals("t1", inverse.getTableName());
        assertEquals("idx_t1", inverse.getName());
    }

    @Test
    void testCreateViewInverseIsDropViewOfTheSameView() {
        CreateViewChange forward = new CreateViewChange();
        forward.setId("f-create-view");
        forward.setType(ChangeTypes.CREATE_VIEW);
        forward.setSchemaName("s1");
        forward.setName("v1");
        forward.setBody("select 1");

        DropViewChange inverse = (DropViewChange) generate(ChangeTypes.CREATE_VIEW, forward);

        assertEquals(ChangeTypes.DROP_VIEW, inverse.getType());
        assertEquals("inv:f-create-view", inverse.getId());
        assertEquals("s1", inverse.getSchemaName());
        assertEquals("v1", inverse.getName());
    }

    // ------------------------------------------------------------------
    // LOSSY properties
    // ------------------------------------------------------------------

    @Test
    void testCreateTableInverseIsDropTableOfTheSameTable() {
        CreateTableChange forward = new CreateTableChange();
        forward.setId("f-create-table");
        forward.setType(ChangeTypes.CREATE_TABLE);
        forward.setSchemaName("s1");
        forward.setName("t1");

        DropTableChange inverse = (DropTableChange) generate(ChangeTypes.CREATE_TABLE, forward);

        assertEquals(ChangeTypes.DROP_TABLE, inverse.getType());
        assertEquals("inv:f-create-table", inverse.getId());
        assertEquals("s1", inverse.getSchemaName());
        assertEquals("t1", inverse.getName());
    }

    @Test
    void testAddColumnInverseIsDropColumnOfTheAddedColumn() {
        AddColumnChange forward = new AddColumnChange();
        forward.setId("f-add-column");
        forward.setType(ChangeTypes.ADD_COLUMN);
        forward.setSchemaName("s1");
        forward.setTableName("t1");
        forward.setColumns(List.of(column("c1")));

        DropColumnChange inverse = (DropColumnChange) generate(ChangeTypes.ADD_COLUMN, forward);

        assertEquals(ChangeTypes.DROP_COLUMN, inverse.getType());
        assertEquals("inv:f-add-column", inverse.getId());
        assertEquals("s1", inverse.getSchemaName());
        assertEquals("t1", inverse.getTableName());
        assertEquals("c1", inverse.getColumnName());
    }

    @Test
    void testMultiColumnAddColumnIsATypedRejection() {
        AddColumnChange forward = new AddColumnChange();
        forward.setId("f-add-multi");
        forward.setType(ChangeTypes.ADD_COLUMN);
        forward.setTableName("t1");
        forward.setColumns(List.of(column("c1"), column("c2")));

        NopException rejection = assertThrows(NopException.class,
                () -> generate(ChangeTypes.ADD_COLUMN, forward));

        assertEquals(ERR_DB_MIGRATION_INVERSE_NOT_GENERATABLE.getErrorCode(),
                rejection.getErrorCode());
        assertEquals(InverseEvidence.FORWARD_PROPERTIES.name(),
                rejection.getParam(ARG_REQUIRED_EVIDENCE));
        assertTrue(String.valueOf(rejection.getParam(ARG_REASON)).contains("composite inverse"),
                String.valueOf(rejection.getParam(ARG_REASON)));
    }

    // ------------------------------------------------------------------
    // CONDITIONAL rejections name their missing evidence
    // ------------------------------------------------------------------

    @Test
    void testConditionalGeneratorsRejectWithTypedEvidence() {
        Map<String, String> expectedEvidence = Map.of(
                ChangeTypes.DROP_COLUMN, InverseEvidence.BEFORE_IMAGE_STRUCTURE.name(),
                ChangeTypes.ALTER_COLUMN, InverseEvidence.BEFORE_IMAGE_STRUCTURE.name(),
                ChangeTypes.DROP_INDEX, InverseEvidence.SCHEMA_META_PROVIDER.name(),
                ChangeTypes.DROP_VIEW, InverseEvidence.SCHEMA_META_PROVIDER.name(),
                ChangeTypes.INSERT_DATA, InverseEvidence.BEFORE_IMAGE_DATA.name(),
                ChangeTypes.UPDATE_DATA, InverseEvidence.BEFORE_IMAGE_DATA.name(),
                ChangeTypes.DELETE_DATA, InverseEvidence.BEFORE_IMAGE_DATA.name());

        for (Map.Entry<String, String> entry : expectedEvidence.entrySet()) {
            DbChangeModel forward = representative(entry.getKey());
            NopException rejection = assertThrows(NopException.class,
                    () -> generate(entry.getKey(), forward), entry.getKey());
            assertEquals(ERR_DB_MIGRATION_INVERSE_NOT_GENERATABLE.getErrorCode(),
                    rejection.getErrorCode(), entry.getKey());
            assertEquals(entry.getValue(), rejection.getParam(ARG_REQUIRED_EVIDENCE),
                    entry.getKey());
            assertNotNull(rejection.getParam(ARG_REASON), entry.getKey());
        }
    }

    // ------------------------------------------------------------------
    // registry consistency: positive + three negatives
    // ------------------------------------------------------------------

    @Test
    void testDefaultRegistrySatisfiesTheInverseBiconditional() {
        for (String changeType : ChangeTypes.ALL) {
            IMigrationChangeHandler handler = registry.get(changeType);
            boolean impossible = handler.getDeclarations().getReversibility()
                    == Reversibility.IMPOSSIBLE;
            assertEquals(impossible, handler.getInverseGenerator() == null, changeType);
        }
    }

    @Test
    void testRegistryRejectsImpossibleWithAGenerator() {
        MigrationHandlerRegistry fresh = new MigrationHandlerRegistry();
        IMigrationChangeHandler handler = new TestHandlers.FixedHandler("neg-impossible",
                new ChangeDeclarations(io.nop.db.migration.api.GuardKind.NONE,
                        io.nop.db.migration.api.ReplayClass.MANUAL,
                        io.nop.db.migration.api.Atomicity.MULTI_STATEMENT,
                        Reversibility.IMPOSSIBLE, null, BeforeImageRequirement.NONE)) {
            @Override
            public IInverseChangeGenerator getInverseGenerator() {
                return context -> new DropTableChange();
            }
        };

        NopException error = assertThrows(NopException.class, () -> fresh.register(handler));

        assertEquals(ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION.getErrorCode(),
                error.getErrorCode());
        assertTrue(error.getMessage().contains("must not provide an inverse generator"),
                error.getMessage());
    }

    @Test
    void testRegistryRejectsReversibleWithoutAGenerator() {
        MigrationHandlerRegistry fresh = new MigrationHandlerRegistry();
        IMigrationChangeHandler handler = new TestHandlers.FixedHandler("neg-no-generator",
                new ChangeDeclarations(io.nop.db.migration.api.GuardKind.NONE,
                        io.nop.db.migration.api.ReplayClass.MANUAL,
                        io.nop.db.migration.api.Atomicity.MULTI_STATEMENT,
                        Reversibility.EXACT, ChangeTypes.RENAME_TABLE, BeforeImageRequirement.NONE));

        NopException error = assertThrows(NopException.class, () -> fresh.register(handler));

        assertEquals(ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION.getErrorCode(),
                error.getErrorCode());
        assertTrue(error.getMessage().contains("must provide its inverse generator"),
                error.getMessage());
    }

    @Test
    void testGeneratedTypeThatDiffersFromTheDeclarationIsRejected() {
        MigrationEngine mismatchEngine = new MigrationEngine();
        mismatchEngine.overrideHandler(new TestHandlers.FixedHandler("renameTable",
                new ChangeDeclarations(io.nop.db.migration.api.GuardKind.NONE,
                        io.nop.db.migration.api.ReplayClass.MANUAL,
                        io.nop.db.migration.api.Atomicity.MULTI_STATEMENT,
                        Reversibility.EXACT, ChangeTypes.RENAME_TABLE, BeforeImageRequirement.NONE)) {
            @Override
            public IInverseChangeGenerator getInverseGenerator() {
                return context -> {
                    DropTableChange wrong = new DropTableChange();
                    wrong.setId(context.getInverseChangeId());
                    wrong.setType(ChangeTypes.DROP_TABLE);
                    return wrong;
                };
            }
        });
        RenameTableChange forward = new RenameTableChange();
        forward.setId("f-mismatch");
        forward.setType(ChangeTypes.RENAME_TABLE);
        forward.setOldTableName("a");
        forward.setNewTableName("b");
        DbMigrationModel migration = migration(forward);

        InverseResolution resolution = new InverseChangeResolver(
                mismatchEngine.getHandlerRegistry()).resolve(migration,
                migration.getChangeset(), 1, new InverseResolutionContext(1, false, null, null));

        assertTrue(resolution.hasIssues());
        assertEquals(CompensabilityReason.INVERSE_REGISTRY_UNAVAILABLE,
                resolution.getFirstIssue().getReason());
        assertTrue(resolution.getFirstIssue().getDetail().contains("produced type [dropTable]"),
                resolution.getFirstIssue().getDetail());
        assertTrue(resolution.getInverseChanges().isEmpty());
    }

    // ------------------------------------------------------------------
    // no second dispatch table
    // ------------------------------------------------------------------

    @Test
    void testThereIsNoSecondTypeToGeneratorTable() throws Exception {
        for (Field field : InverseChangeResolver.class.getDeclaredFields()) {
            assertFalse(Map.class.isAssignableFrom(field.getType()),
                    "the resolver is a view over the handler table, not a second map: " + field);
        }
        Path sourceRoot = Paths.get("src/main/java/io/nop/db/migration");
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(sourceRoot)) {
            for (Path file : files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .collect(Collectors.toList())) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                if (source.matches("(?s).*Map<[^>]*IInverseChangeGenerator.*")) {
                    offenders.add(file.getFileName().toString());
                }
            }
        }
        assertTrue(offenders.isEmpty(), "no inverse dispatch map may exist: " + offenders);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private DbChangeModel generate(String changeType, DbChangeModel forward) {
        IMigrationChangeHandler handler = registry.get(changeType);
        assertNotNull(handler, changeType);
        IInverseChangeGenerator generator = handler.getInverseGenerator();
        assertNotNull(generator, changeType);
        return generator.generate(context(forward));
    }

    private static InverseChangeContext context(DbChangeModel forward) {
        return new InverseChangeContext(forward, "1.0.0", 0, 1, null, null);
    }

    private static ColumnDefinition column(String name) {
        ColumnDefinition column = new ColumnDefinition();
        column.setName(name);
        return column;
    }

    private static DbMigrationModel migration(DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion("1.0.0");
        migration.setDescription("inverse registry probe");
        migration.setChangeset(List.of(changes));
        return migration;
    }

    /**
     * A minimal well-formed model per change type. IMPOSSIBLE types have no generator and
     * are not needed here; every other type has one.
     */
    private static DbChangeModel representative(String changeType) {
        switch (changeType) {
            case ChangeTypes.CREATE_TABLE: {
                CreateTableChange change = new CreateTableChange();
                change.setId("f-createTable");
                change.setType(changeType);
                change.setName("t1");
                return change;
            }
            case ChangeTypes.RENAME_TABLE: {
                RenameTableChange change = new RenameTableChange();
                change.setId("f-renameTable");
                change.setType(changeType);
                change.setOldTableName("a");
                change.setNewTableName("b");
                return change;
            }
            case ChangeTypes.RENAME_COLUMN: {
                RenameColumnChange change = new RenameColumnChange();
                change.setId("f-renameColumn");
                change.setType(changeType);
                change.setTableName("t1");
                change.setColumnName("a");
                change.setNewColumnName("b");
                return change;
            }
            case ChangeTypes.ADD_COLUMN: {
                AddColumnChange change = new AddColumnChange();
                change.setId("f-addColumn");
                change.setType(changeType);
                change.setTableName("t1");
                change.setColumns(List.of(column("c1")));
                return change;
            }
            case ChangeTypes.DROP_COLUMN: {
                DropColumnChange change = new DropColumnChange();
                change.setId("f-dropColumn");
                change.setType(changeType);
                change.setTableName("t1");
                change.setColumnName("c1");
                return change;
            }
            case ChangeTypes.ALTER_COLUMN: {
                AlterColumnChange change = new AlterColumnChange();
                change.setId("f-alterColumn");
                change.setType(changeType);
                change.setTableName("t1");
                change.setColumnName("c1");
                change.setNewType(io.nop.commons.type.StdSqlType.VARCHAR);
                return change;
            }
            case ChangeTypes.CREATE_INDEX: {
                CreateIndexChange change = new CreateIndexChange();
                change.setId("f-createIndex");
                change.setType(changeType);
                change.setTableName("t1");
                change.setName("idx1");
                return change;
            }
            case ChangeTypes.DROP_INDEX: {
                DropIndexChange change = new DropIndexChange();
                change.setId("f-dropIndex");
                change.setType(changeType);
                change.setTableName("t1");
                change.setName("idx1");
                return change;
            }
            case ChangeTypes.CREATE_VIEW: {
                CreateViewChange change = new CreateViewChange();
                change.setId("f-createView");
                change.setType(changeType);
                change.setName("v1");
                return change;
            }
            case ChangeTypes.DROP_VIEW: {
                DropViewChange change = new DropViewChange();
                change.setId("f-dropView");
                change.setType(changeType);
                change.setName("v1");
                return change;
            }
            case ChangeTypes.INSERT_DATA: {
                InsertDataChange change = new InsertDataChange();
                change.setId("f-insertData");
                change.setType(changeType);
                change.setTableName("t1");
                return change;
            }
            case ChangeTypes.UPDATE_DATA: {
                UpdateDataChange change = new UpdateDataChange();
                change.setId("f-updateData");
                change.setType(changeType);
                change.setTableName("t1");
                return change;
            }
            case ChangeTypes.DELETE_DATA: {
                DeleteDataChange change = new DeleteDataChange();
                change.setId("f-deleteData");
                change.setType(changeType);
                change.setTableName("t1");
                return change;
            }
            case ChangeTypes.SCRIPT: {
                // WI23: the declared-reversible script representative carries a
                // compensate body so the generator can produce its inverse
                ScriptChange change = new ScriptChange();
                change.setId("f-script");
                change.setType(changeType);
                change.setBody(compileXpl("null"));
                change.setCompensate(compileXpl("null"));
                return change;
            }
            case ChangeTypes.LOAD_DATA: {
                io.nop.db.migration.model.LoadDataChange change =
                        new io.nop.db.migration.model.LoadDataChange();
                change.setId("f-loadData");
                change.setType(changeType);
                change.setTableName("t1");
                change.setFile("data.csv");
                change.setDeleteKey("id");
                io.nop.db.migration.model.LoadDataColumnModel column =
                        new io.nop.db.migration.model.LoadDataColumnModel();
                column.setName("id");
                column.setType(io.nop.db.migration.LoadDataColumnType.NUMERIC);
                change.setColumns(List.of(column));
                return change;
            }
            default:
                throw new IllegalArgumentException("no representative model for " + changeType);
        }
    }

    private static IEvalAction compileXpl(String source) {
        XLangCompileTool tool = XLang.newCompileTool().allowUnregisteredScopeVar(true);
        IClassModel sqlClass = ReflectionManager.instance().loadClassModel(SQL.class.getName());
        tool.getScope().addImportedClass("SQL", new ImportClassDefinition(sqlClass));
        return tool.compileFullExpr(
                io.nop.api.core.util.SourceLocation.fromPath("inverse-registry-test.xpl"), source);
    }
}
