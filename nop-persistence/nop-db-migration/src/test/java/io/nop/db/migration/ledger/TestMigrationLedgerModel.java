/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.ledger;

import io.nop.commons.type.StdDataType;
import io.nop.commons.type.StdSqlType;
import io.nop.commons.util.MavenDirHelper;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.OrmTestSupport;
import io.nop.db.migration.core.MigrationHistoryManager;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.entity.NopDbMigrationLedgerUpgrade;
import io.nop.orm.model.IColumnModel;
import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.IOrmModel;
import io.nop.orm.model.OrmEntityModel;
import io.nop.orm.model.OrmIndexModel;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The ledger schema is owned by one ORM model: identity, columns and indexes
 * are asserted here from the loaded model (not from hand-written DDL).
 */
class TestMigrationLedgerModel extends AbstractMigrationTestCase {

    @Test
    void testLoadsTwoLedgerEntitiesFromSingleOrmResource() {
        MigrationLedgerModel model = MigrationLedgerModel.load();

        assertNotNull(model.getOrmModel());
        assertEquals(2, model.getLedgerEntities().size());
        assertEquals(MigrationLedgerModel.HISTORY_TABLE_NAME, model.getHistoryEntity().getTableName());
        assertEquals(MigrationLedgerModel.CHANGE_TABLE_NAME, model.getChangeEntity().getTableName());
    }

    @Test
    void testOrmResourceIsLoadableThroughResourceComponentManager() {
        Object model = ResourceComponentManager.instance()
                .loadComponentModel(MigrationLedgerModel.ORM_RESOURCE_PATH);
        assertTrue(model instanceof IOrmModel,
                "the ledger ORM must be loadable through the registered orm.xml model loader");
    }

    @Test
    void testTimeColumnsUseDatetimeStdDataType() throws Exception {
        MigrationLedgerModel model = MigrationLedgerModel.load();

        for (String prop : List.of("installedOn", "createTime", "updateTime")) {
            IColumnModel column = MigrationLedgerModel.requireColumn(model.getHistoryEntity(), prop);
            assertEquals(StdDataType.DATETIME, column.getStdDataType(),
                    "history." + prop + " must use the datetime domain (TIMESTAMP SQL type kept)");
            assertEquals(StdSqlType.TIMESTAMP, column.getStdSqlType(),
                    "history." + prop + " must keep the TIMESTAMP SQL type (no physical DDL change)");
        }
        IColumnModel changeInstalledOn = MigrationLedgerModel.requireColumn(model.getChangeEntity(), "installedOn");
        assertEquals(StdDataType.DATETIME, changeInstalledOn.getStdDataType(),
                "change.installedOn");
        assertEquals(StdSqlType.TIMESTAMP, changeInstalledOn.getStdSqlType());
        for (String prop : List.of("startedOn", "updatedOn")) {
            IColumnModel column = MigrationLedgerModel.requireColumn(model.getMarkerEntity(), prop);
            assertEquals(StdDataType.DATETIME, column.getStdDataType(),
                    "marker." + prop);
            assertEquals(StdSqlType.TIMESTAMP, column.getStdSqlType());
        }

        // the generated entities are java.time based: that is what removes
        // java.sql.Timestamp from the module's main sources
        assertEquals(LocalDateTime.class,
                NopDbMigrationHistory.class.getMethod("getInstalledOn").getReturnType());
        assertEquals(LocalDateTime.class,
                NopDbMigrationChange.class.getMethod("setInstalledOn", LocalDateTime.class)
                        .getParameterTypes()[0]);
        assertEquals(LocalDateTime.class,
                NopDbMigrationLedgerUpgrade.class.getMethod("getStartedOn").getReturnType());
    }

    @Test
    void testBeforeImageColumnsAreAdditiveAndTyped() throws Exception {
        MigrationLedgerModel model = MigrationLedgerModel.load();

        assertEquals(StdSqlType.VARCHAR, MigrationLedgerModel.requireColumn(
                model.getChangeEntity(), MigrationLedgerModel.PROP_BEFORE_IMAGE_STATUS).getStdSqlType());
        assertEquals(StdSqlType.VARCHAR, MigrationLedgerModel.requireColumn(
                model.getChangeEntity(), MigrationLedgerModel.PROP_BEFORE_IMAGE_KIND).getStdSqlType());
        assertEquals(StdSqlType.VARCHAR, MigrationLedgerModel.requireColumn(
                model.getChangeEntity(), MigrationLedgerModel.PROP_BEFORE_IMAGE_REASON).getStdSqlType());
        IColumnModel content = MigrationLedgerModel.requireColumn(
                model.getChangeEntity(), MigrationLedgerModel.PROP_BEFORE_IMAGE);
        assertEquals(StdSqlType.CLOB, content.getStdSqlType(),
                "the image content is a CLOB, the header stays small");
        assertFalse(content.isMandatory(), "the before-image columns are additive and nullable");

        // the generated carrier exposes the typed properties
        assertEquals(String.class,
                NopDbMigrationChange.class.getMethod("getBeforeImageStatus").getReturnType());
        assertEquals(String.class,
                NopDbMigrationChange.class.getMethod("getBeforeImage").getReturnType());
    }

    @Test
    void testHistoryIdentityIsVersionWithUniqueIndex() {
        MigrationLedgerModel model = MigrationLedgerModel.load();
        OrmEntityModel history = model.getHistoryEntity();

        assertEquals(List.of("version"), history.getPkColumnNames());

        OrmIndexModel ukVersion = history.getIndexes().stream()
                .filter(index -> "uk_nop_db_migration_history_version".equals(index.getName()))
                .findFirst().orElseThrow();
        assertTrue(Boolean.TRUE.equals(ukVersion.getUnique()),
                "the version unique index must be declared as an index (D3)");
        assertEquals(List.of("version"),
                ukVersion.getColumns().stream().map(col -> col.getName()).toList());
    }

    @Test
    void testChangeIdentityIsVersionAttemptChangeId() {
        MigrationLedgerModel model = MigrationLedgerModel.load();

        assertEquals(List.of("version", "attempt", "changeId"),
                model.getChangeEntity().getPkColumnNames());
    }

    @Test
    void testNoIdAndNoSuccessColumns() {
        MigrationLedgerModel model = MigrationLedgerModel.load();

        for (IEntityModel entity : model.getLedgerEntities()) {
            assertNull(entity.getColumn("id", true), entity.getTableName() + " must not have an id column");
            assertNull(entity.getColumn("success", true),
                    entity.getTableName() + " must not have a success column");
        }
    }

    @Test
    void testOnlyPrimaryKeyColumnsAreMandatory() {
        MigrationLedgerModel model = MigrationLedgerModel.load();

        for (IEntityModel entity : model.getLedgerEntities()) {
            for (IColumnModel column : entity.getColumns()) {
                if (!column.isPrimary()) {
                    assertFalse(column.isMandatory(), entity.getTableName() + "." + column.getCode()
                            + " must stay nullable (D4)");
                }
            }
        }
    }

    @Test
    void testDeltaOverrideOfLedgerOrmColumnIsApplied() {
        // src/test/resources/_vfs/_delta/default/nop/db-migration/orm/app.orm.xml
        // overrides the labels column precision: the loader must be Delta-aware.
        MigrationLedgerModel model = MigrationLedgerModel.load();

        IColumnModel labels = MigrationLedgerModel.requireColumn(model.getHistoryEntity(), "labels");
        assertEquals(Integer.valueOf(600), labels.getPrecision());
    }

    @Test
    void testTransientHistoryEntityRoundTrip() {
        MigrationLedgerModel model = MigrationLedgerModel.load();

        NopDbMigrationHistory entity = model.newHistoryEntity();
        entity.setVersion("1.0.0");
        entity.setState(LedgerStates.SUCCEEDED);
        entity.setAttempt(2);
        entity.setInstalledBy("tester");

        assertEquals("1.0.0", entity.getVersion());
        assertEquals(LedgerStates.SUCCEEDED, entity.getState());
        assertEquals(Integer.valueOf(2), entity.getAttempt());
        assertEquals("tester", entity.getInstalledBy());
        assertEquals(2, entity.orm_propValueByName("attempt"));
        assertEquals(model.getHistoryEntity().getName(), entity.orm_entityName());
        assertEquals("1.0.0", entity.orm_id());
    }

    @Test
    void testTransientChangeEntityRoundTrip() {
        MigrationLedgerModel model = MigrationLedgerModel.load();

        NopDbMigrationChange entity = model.newChangeEntity();
        entity.setVersion("1.0.0");
        entity.setAttempt(1);
        entity.setChangeId("change-1");
        entity.setRunKind(LedgerRunKind.APPLY.name());
        entity.setState(LedgerStates.SUCCEEDED);
        entity.setCompensatedByAttempt(2);

        assertEquals("1.0.0", entity.getVersion());
        assertEquals(Integer.valueOf(1), entity.getAttempt());
        assertEquals("change-1", entity.getChangeId());
        assertEquals(LedgerStates.SUCCEEDED, entity.getState());
        assertEquals(Integer.valueOf(2), entity.getCompensatedByAttempt());
        assertEquals("change-1", entity.orm_propValueByName("changeId"));
        assertEquals(model.getChangeEntity().getName(), entity.orm_entityName());
    }

    @Test
    void testLedgerSourcesUseNeitherOrmSessionNorRawJdbc() throws IOException {
        File projectDir = MavenDirHelper.projectDir(TestMigrationLedgerModel.class);
        List<File> sources = new ArrayList<>();
        sources.addAll(javaFiles(new File(projectDir, "src/main/java/io/nop/db/migration/ledger")));
        sources.add(new File(projectDir,
                "src/main/java/io/nop/db/migration/core/MigrationHistoryManager.java"));
        assertFalse(sources.isEmpty());

        for (File source : sources) {
            String text = stripComments(Files.readString(source.toPath(), StandardCharsets.UTF_8));
            for (String forbidden : List.of("IOrmTemplate", "IOrmSession", "DatabaseMetaData",
                    "ResultSet", "java.sql.Connection", "Connection ")) {
                assertFalse(text.contains(forbidden),
                        source.getName() + " must not use " + forbidden);
            }
            assertFalse(text.toUpperCase().contains("CREATE TABLE"),
                    source.getName() + " must not hand-write ledger CREATE TABLE SQL");
        }
    }

    private static List<File> javaFiles(File dir) {
        List<File> ret = new ArrayList<>();
        File[] files = dir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isDirectory()) {
                    ret.addAll(javaFiles(file));
                } else if (file.getName().endsWith(".java")) {
                    ret.add(file);
                }
            }
        }
        return ret;
    }

    private static String stripComments(String text) {
        return text.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("//[^\\n]*", " ");
    }

    @Test
    void testOrmLoadWriteRoundTripOfTheBeforeImageColumns() {
        String querySpace = "default";
        MigrationLedgerStore store = new MigrationLedgerStore(jdbcTemplate, querySpace);
        new MigrationHistoryManager(jdbcTemplate, querySpace).ensureHistoryTableExists(dialect);

        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion("1.0.0");
        row.setAttempt(1);
        row.setChangeId("c1");
        row.setRunKind("APPLY");
        row.setApplyAttempt(1);
        row.setChangeOrder(0);
        row.setChangeType("updateData");
        row.setState("RUNNING");
        row.setInstalledOn(LocalDateTime.now());
        store.insertChange(row);

        String content = "{\"formatVersion\":1,\"identity\":{\"version\":\"1.0.0\","
                + "\"applyAttempt\":1,\"changeId\":\"c1\",\"changeType\":\"updateData\"},"
                + "\"structure\":[]}";

        try (OrmTestSupport orm = OrmTestSupport.create(jdbcTemplate,
                MigrationLedgerModel.ORM_RESOURCE_PATH)) {
            io.nop.orm.IOrmTemplate template = orm.getOrmTemplate();
            transactionTemplate.runInTransaction(querySpace,
                    io.nop.api.core.annotations.txn.TransactionPropagation.REQUIRED, txn -> {
                        template.runInSession(session -> {
                            Object pk = new io.nop.db.migration.entity._gen
                                    .NopDbMigrationChangePkBuilder()
                                    .setVersion("1.0.0").setAttempt(1).setChangeId("c1").build();
                            NopDbMigrationChange loaded = (NopDbMigrationChange)
                                    session.get(NopDbMigrationChange.class.getName(), pk);
                            assertNotNull(loaded);
                            assertNull(loaded.getBeforeImageStatus());
                            loaded.setBeforeImageStatus("CAPTURED");
                            loaded.setBeforeImageKind("DATA");
                            loaded.setBeforeImage(content);
                            session.flush();
                            return null;
                        });
                        return null;
                    });

            // the dedicated read entries see the ORM-written image
            NopDbMigrationChange header = store.loadBeforeImageHeader("1.0.0", 1, "c1");
            assertEquals("CAPTURED", header.getBeforeImageStatus());
            assertEquals("DATA", header.getBeforeImageKind());
            assertEquals(content, store.loadBeforeImageContent("1.0.0", 1, "c1"));
            // ... while the standard load never projects it
            NopDbMigrationChange standard = store.loadChange("1.0.0", 1, "c1");
            assertNull(standard.getBeforeImageStatus());
            assertNull(standard.getBeforeImage());
        }
    }
}
