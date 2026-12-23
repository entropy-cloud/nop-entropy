/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.ledger;

import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.impl.FileResource;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.OrmModel;
import io.nop.orm.model.loader.OrmModelLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Rollback drill for the before-image ledger columns (plan Phase 5, Risks And Rollback).
 *
 * <p>The scenario: a deployed ledger already carries the four before-image columns, then the
 * WI11 code is rolled back to a model that does not know them. The structural fingerprint of
 * the ledger treats unknown columns as incompatible, so the drill proves (a) the unprepared
 * rollback reports {@code LEDGER_SCHEMA_MISMATCH} naming the columns instead of failing
 * silently, (b) the documented preparation (drop the columns, accepting the loss of the
 * stored images) leaves a structure the old code accepts, and (c) redeploying the WI11 code
 * heals the columns back additively.
 *
 * <p>The pre-WI11 model is simulated by stripping the four {@code beforeImage*} column
 * declarations from the current ORM text; it is the same file in every other respect.
 */
class TestLedgerBeforeImageRollbackDrill extends AbstractMigrationTestCase {

    private static final String QUERY_SPACE = "default";
    private static final String CHANGE = MigrationLedgerModel.CHANGE_TABLE_NAME;

    @TempDir
    Path tempDir;

    private MigrationLedgerModel ledgerModel;
    private MigrationLedgerBootstrap bootstrap;

    @BeforeEach
    void setUpLedger() throws Exception {
        super.setUp();
        ledgerModel = MigrationLedgerModel.load();
        bootstrap = new MigrationLedgerBootstrap(jdbcTemplate, QUERY_SPACE, ledgerModel);
    }

    @Test
    void testRollbackAfterBeforeImageColumnsWereDeployedDoesNotDeadEnd() throws Exception {
        bootstrap.bootstrap(dialect);
        for (String prop : MigrationLedgerModel.CHANGE_BEFORE_IMAGE_PROPS) {
            assertTrue(jdbcTemplate.existsColumn(QUERY_SPACE, null, CHANGE,
                    MigrationLedgerModel.columnCode(ledgerModel.getChangeEntity(), prop)), prop);
        }

        IEntityModel oldChange = loadPreBeforeImageChangeEntity();

        // 1. Without the documented preparation the old code sees the four columns as extras:
        //    an explicit LEDGER_SCHEMA_MISMATCH that names them (not a silent dead end).
        LedgerTableInspection unprepared = bootstrap.inspect(oldChange);
        assertTrue(unprepared.isMismatch(), unprepared.getActualSummary());
        assertEquals(List.of("BEFORE_IMAGE", "BEFORE_IMAGE_KIND", "BEFORE_IMAGE_REASON", "BEFORE_IMAGE_STATUS"),
                unprepared.getExtraColumns().stream()
                        .map(name -> name.toUpperCase(Locale.ROOT)).sorted().collect(Collectors.toList()));
        assertTrue(unprepared.getActualSummary().contains("BEFORE_IMAGE"), unprepared.getActualSummary());

        // 2. Documented preparation: drop the before-image columns (the stored images are lost)
        //    before rolling back the code.
        for (String prop : MigrationLedgerModel.CHANGE_BEFORE_IMAGE_PROPS) {
            executeSql("ALTER TABLE " + CHANGE + " DROP COLUMN "
                    + MigrationLedgerModel.columnCode(ledgerModel.getChangeEntity(), prop));
        }
        LedgerTableInspection prepared = bootstrap.inspect(oldChange);
        assertFalse(prepared.isMismatch(), prepared.getActualSummary());
        assertTrue(prepared.isCompatible(), prepared.getActualSummary());

        // 3. Redeploying the WI11 code heals the missing columns additively instead of failing.
        bootstrap.bootstrap(dialect);
        for (LedgerTableInspection inspection : bootstrap.inspect()) {
            assertTrue(inspection.isCompatible(), inspection.getActualSummary());
        }
        for (String prop : MigrationLedgerModel.CHANGE_BEFORE_IMAGE_PROPS) {
            assertTrue(jdbcTemplate.existsColumn(QUERY_SPACE, null, CHANGE,
                    MigrationLedgerModel.columnCode(ledgerModel.getChangeEntity(), prop)), prop);
        }
    }

    /**
     * The pre-WI11 view of the change entity: the current ORM text without the four
     * before-image column declarations.
     */
    private IEntityModel loadPreBeforeImageChangeEntity() throws Exception {
        IResource orm = VirtualFileSystem.instance().getRawResource(MigrationLedgerModel.ORM_RESOURCE_PATH, false);
        String text = orm.readText();
        String stripped = text.replaceAll("<column name=\"beforeImage\\w*\"[^>]*/>", "");
        assertNotEquals(text, stripped, "the drill must actually remove the before-image columns");

        Path file = tempDir.resolve("app-before-wi11.orm.xml");
        Files.write(file, stripped.getBytes(StandardCharsets.UTF_8));

        OrmModel oldModel = new OrmModelLoader().loadFromResource(new FileResource(file.toFile()), false);
        IEntityModel change = oldModel.getEntityModel(MigrationLedgerModel.CHANGE_ENTITY_NAME);
        assertNotNull(change);
        for (String prop : MigrationLedgerModel.CHANGE_BEFORE_IMAGE_PROPS) {
            assertNull(change.getColumn(prop, true), prop);
        }
        return change;
    }
}
