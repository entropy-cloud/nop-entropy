/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.api.DdlKind;
import io.nop.db.migration.api.DdlStatement;
import io.nop.db.migration.api.DmlStatement;
import io.nop.db.migration.api.EqlStatement;
import io.nop.db.migration.api.EscapeHatchSource;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.api.LoadDataStatement;
import io.nop.db.migration.api.MigrationFileFingerprint;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.api.SqlFileStatement;
import io.nop.db.migration.api.SqlScript;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.LoadDataChange;
import io.nop.db.migration.model.SqlFileChange;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Structural pins of the statement IR (D2): pure data, four kinds, no EQL
 * producer in this work item.
 */
class TestMigrationStatementContract {

    private static final List<Class<? extends MigrationStatement>> STATEMENT_CLASSES = List.of(
            DdlStatement.class, EqlStatement.class, DmlStatement.class, EscapeHatchStatement.class,
            LoadDataStatement.class, SqlFileStatement.class);

    private static final Set<Class<?>> ALLOWED_FIELD_TYPES = Set.of(
            String.class, int.class, boolean.class, List.class, DbChangeModel.class,
            DdlKind.class, EscapeHatchSource.class, LoadDataChange.class, SqlFileChange.class,
            MigrationFileFingerprint.class, SqlScript.class);

    @Test
    void testStatementsArePureDataWithoutExecutorsCallbacksOrConnections() {
        for (Class<? extends MigrationStatement> statementClass : STATEMENT_CLASSES) {
            for (Class<?> type = statementClass; type != null && type != MigrationStatement.class;
                 type = type.getSuperclass()) {
                for (Field field : type.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) {
                        continue;
                    }
                    assertTrue(ALLOWED_FIELD_TYPES.contains(field.getType()),
                            statementClass.getSimpleName() + "." + field.getName()
                                    + " has a non-data type: " + field.getType().getName());
                    String typeName = field.getType().getName();
                    assertFalse(typeName.contains("Executor") || typeName.contains("Renderer")
                                    || typeName.contains("JdbcTemplate") || typeName.contains("Connection")
                                    || typeName.contains("Function"),
                            statementClass.getSimpleName() + "." + field.getName() + ": " + typeName);
                }
            }
        }
    }

    @Test
    void testExactlySixStatementKinds() {
        assertEquals(Set.of(MigrationStatementKind.DDL, MigrationStatementKind.EQL,
                        MigrationStatementKind.DML, MigrationStatementKind.ESCAPE_HATCH,
                        MigrationStatementKind.LOAD_DATA, MigrationStatementKind.SQL_FILE),
                Set.of(MigrationStatementKind.values()));
        assertEquals(6, MigrationStatementKind.values().length);
    }

    @Test
    void testNoHandlerInThisWorkItemProducesAnEqlStatement() throws Exception {
        List<String> producers = new ArrayList<>();
        try (Stream<Path> files = Files.walk(TestZeroBareJdbcSourceScan.realSourceRoot())) {
            for (Path file : files.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .collect(Collectors.toList())) {
                String masked = TestZeroBareJdbcSourceScan.mask(
                        Files.readString(file, StandardCharsets.UTF_8));
                if (masked.contains("new EqlStatement(")
                        && !file.getFileName().toString().equals("EqlStatement.java")) {
                    producers.add(file.getFileName().toString());
                }
            }
        }
        // WI18 Phase 1 (D1): EqlHandler is the single EQL producer
        assertEquals(java.util.List.of("EqlHandler.java"), producers,
                "EqlHandler must be the only producer of Eql statements");
    }

    @Test
    void testDmlCarriesOrderedImmutableParamsAndUnsafeWhereFlag() {
        DmlStatement statement = new DmlStatement("UPDATE t SET a = ? WHERE b = ?",
                List.of("first", 2), "change-1", true);

        assertEquals(List.of("first", 2), statement.getParams());
        assertEquals("change-1", statement.getChangeId());
        assertTrue(statement.isUnsafeLegacyWhere());
        assertThrows(UnsupportedOperationException.class, () -> statement.getParams().add("x"));
    }

    @Test
    void testEscapeHatchCustomChangeCarriesTheModelAsInput() {
        CreateTableChange change = new CreateTableChange();
        change.setId("custom-1");
        change.setType("customChange");

        EscapeHatchStatement statement = EscapeHatchStatement.customChange(change);

        assertEquals(EscapeHatchSource.CUSTOM_CHANGE, statement.getSource());
        assertTrue(statement.isUnsafe());
        assertEquals(change, statement.getInput());
        assertEquals(null, statement.getPayload());
    }

    @Test
    void testDdlStatementKeepsIdentityAndNeutralInput() {
        CreateTableChange change = new CreateTableChange();
        change.setId("c-1");
        change.setType("createTable");

        DdlStatement statement = new DdlStatement("c-1", "1.0.0", 2, DdlKind.CREATE_TABLE,
                change, "CREATE TABLE t (id INT)", List.of());

        assertEquals("c-1", statement.getChangeId());
        assertEquals("1.0.0", statement.getVersion());
        assertEquals(2, statement.getChangeOrder());
        assertEquals(DdlKind.CREATE_TABLE, statement.getDdlKind());
        assertEquals(change, statement.getInput());
        assertEquals(MigrationStatementKind.DDL, statement.getKind());
    }
}
