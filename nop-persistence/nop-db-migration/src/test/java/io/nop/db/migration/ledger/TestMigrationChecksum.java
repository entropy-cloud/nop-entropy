/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.ledger;

import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.core.MigrationCanonicalizer;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationFileScanner;
import io.nop.db.migration.core.MigrationHistoryManager;
import io.nop.db.migration.core.MigrationRecord;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DbTypeFilterChange;
import io.nop.db.migration.model.DeleteDataChange;
import io.nop.db.migration.model.EqlChange;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.model.UpdateDataChange;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHECKSUM;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHECKSUM_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ARG_DECLARED_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DERIVED_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED_CHECKSUM;
import static io.nop.db.migration.DbMigrationErrors.ARG_IDENTITY_FIELD;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_IDENTITY_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNSUPPORTED_CHECKSUM_VERSION;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2: semantic checksum algorithm family (D8/D9).
 *
 * <p>Covers the V2 registry (no automatic V1 path), the canonical projection and
 * its single-change form, golden vectors, legacy-row handling, identity
 * consistency and the MigrationEngine wiring.</p>
 */
class TestMigrationChecksum extends AbstractMigrationTestCase {

    private static final String CHECKSUM_ROOT = "/nop/db-migration/checksum";
    private static final String XML_DIR = CHECKSUM_ROOT + "/xml";
    private static final String JSON_DIR = CHECKSUM_ROOT + "/json";
    private static final String YAML_DIR = CHECKSUM_ROOT + "/yaml";
    private static final String V2_CONTRACT = "/nop/db-migration/v2-contract";

    private static final String V2 = MigrationChecksumAlgorithms.currentVersion();

    // Golden vectors: constants, not recomputed values, so an accidental change
    // of the projection or of the hash framing fails loudly.
    private static final String GOLDEN_V2_MIGRATION_CHECKSUM =
        "3f0d5cad054508d9dc20a5c40c8595b1808a82f7d793e651f9dd98a84296b207";
    private static final String GOLDEN_V2_CHANGE_CHECKSUM =
        "59928caa2f99f256c8da1e11e0b3bfcffaad2d2da55c5153e3424f2ef1c75ec6";
    private static final String GOLDEN_V2_CHANGE_PROJECTION =
        "{\"body\":\"insert into checksum_t (id, name) values (1, 'a')\",\"dbSpecific\":[],"
            + "\"id\":\"s1\",\"reason\":\"checksum fixture insert\",\"splitStatements\":true,"
            + "\"stripComments\":false,\"type\":\"sql\"}";

    private final MigrationFileScanner scanner = new MigrationFileScanner();
    private final MigrationEngine engine = new MigrationEngine();

    // ---- registry -------------------------------------------------------

    @Test
    void testRegistryRegistersOnlyV2AndHasNoAutomaticV1Path() {
        assertEquals(Set.of(LedgerChecksumVersions.V2),
            MigrationChecksumAlgorithms.registeredVersions());

        assertTrue(MigrationChecksumAlgorithms.isLegacy(null));
        assertTrue(MigrationChecksumAlgorithms.isLegacy(LedgerChecksumVersions.LEGACY_UNKNOWN));
        assertFalse(MigrationChecksumAlgorithms.isLegacy(V2));

        for (String unsupported : new String[]{"1", "V1", LedgerChecksumVersions.LEGACY_UNKNOWN, "V9"}) {
            NopException e = assertThrows(NopException.class,
                () -> MigrationChecksumAlgorithms.require(unsupported), unsupported);
            assertEquals(ERR_DB_MIGRATION_UNSUPPORTED_CHECKSUM_VERSION.getErrorCode(), e.getErrorCode());
            assertEquals(unsupported, e.getParam(ARG_CHECKSUM_VERSION),
                "the error must name the unsupported version instead of falling back");
        }
        assertThrows(NopException.class, () -> MigrationChecksumAlgorithms.require(null),
            "a missing version is unsupported too, not 'use the latest'");
    }

    // ---- format equivalence --------------------------------------------

    @Test
    void testXmlJsonYamlEquivalentModelsHaveSameProjectionAndV2Checksum() {
        DbMigrationModel xml = loadOne(XML_DIR);
        DbMigrationModel json = loadOne(JSON_DIR);
        DbMigrationModel yaml = loadOne(YAML_DIR);

        String canonical = MigrationCanonicalizer.canonicalize(xml);
        assertEquals(canonical, MigrationCanonicalizer.canonicalize(json),
            "XML and JSON must project to the same canonical form");
        assertEquals(canonical, MigrationCanonicalizer.canonicalize(yaml),
            "XML and YAML must project to the same canonical form");

        String checksum = MigrationChecksumAlgorithms.checksum(V2, xml);
        assertEquals(checksum, MigrationChecksumAlgorithms.checksum(V2, json));
        assertEquals(checksum, MigrationChecksumAlgorithms.checksum(V2, yaml));
    }

    // ---- golden vectors -------------------------------------------------

    @Test
    void testV2MigrationGoldenVector() {
        DbMigrationModel model = loadOne(XML_DIR);
        assertEquals(GOLDEN_V2_MIGRATION_CHECKSUM, MigrationChecksumAlgorithms.checksum(V2, model));
    }

    @Test
    void testV2ChangeGoldenVector() {
        DbMigrationModel model = loadOne(XML_DIR);
        assertEquals(GOLDEN_V2_CHANGE_CHECKSUM,
            MigrationChecksumAlgorithms.changeChecksum(V2, change(model, "s1")));
    }

    @Test
    void testV2SingleChangeProjectionGolden() {
        DbMigrationModel model = loadOne(XML_DIR);
        assertEquals(GOLDEN_V2_CHANGE_PROJECTION,
            MigrationCanonicalizer.canonicalizeChange(change(model, "s1")));
    }

    // ---- whitespace vs semantics ---------------------------------------

    @Test
    void testWhitespaceOnlyDifferenceKeepsV2() {
        DbMigrationModel model = loadOne(XML_DIR);
        String before = MigrationChecksumAlgorithms.checksum(V2, model);
        String changeBefore = MigrationChecksumAlgorithms.changeChecksum(V2, change(model, "s1"));

        ((SqlChange) change(model, "s1")).setBody("  insert   into checksum_t\n\t(id, name) values (1, 'a')  ");

        assertEquals(before, MigrationChecksumAlgorithms.checksum(V2, model),
            "whitespace-only EQL/SQL changes must not change the semantic checksum");
        assertEquals(changeBefore,
            MigrationChecksumAlgorithms.changeChecksum(V2, change(model, "s1")),
            "whitespace-only EQL/SQL changes must not change the change-level checksum");
    }

    @Test
    void testNonSemanticMetadataKeepsV2() {
        DbMigrationModel model = loadOne(XML_DIR);
        String before = MigrationChecksumAlgorithms.checksum(V2, model);

        model.setDescription("another description");
        model.setAuthor("someone else");
        model.setContexts("dev");
        model.setLabels("other");

        assertEquals(before, MigrationChecksumAlgorithms.checksum(V2, model),
            "description/author/contexts/labels must not participate in the semantic checksum");
    }

    @Test
    void testSemanticChangePerChangeFamilyChangesV2() {
        List<FamilyMutation> families = List.of(
            new FamilyMutation("createTable.name", m -> ((CreateTableChange) change(m, "t1")).setName("other_t")),
            new FamilyMutation("column.size",
                m -> column((CreateTableChange) change(m, "t1"), "name").setSize(101)),
            new FamilyMutation("renameTable.newTableName",
                m -> ((RenameTableChange) change(m, "t2")).setNewTableName("other_new")),
            new FamilyMutation("alterColumn.newSize",
                m -> ((AlterColumnChange) change(m, "a1")).setNewSize(201)),
            new FamilyMutation("createIndex.name",
                m -> ((CreateIndexChange) change(m, "i1")).setName("idx_other")),
            new FamilyMutation("createView.body",
                m -> ((CreateViewChange) change(m, "v1")).setBody("select o.id from TestV2 o")),
            new FamilyMutation("insert.tableName",
                m -> ((InsertDataChange) change(m, "d1")).setTableName("other")),
            new FamilyMutation("update.where",
                m -> ((UpdateDataChange) change(m, "d2")).setWhere("id = 2")),
            new FamilyMutation("delete.where",
                m -> ((DeleteDataChange) change(m, "d3")).setWhere("id = 2")),
            new FamilyMutation("eql.body",
                m -> ((EqlChange) change(m, "e1")).setBody("update TestV2 set name = 'delta' where id = 1")),
            new FamilyMutation("sql.body",
                m -> ((SqlChange) change(m, "s1")).setBody("alter table test_v2 add column raw_col2 varchar(10)")),
            new FamilyMutation("dbTypeFilter.nestedSql.body",
                m -> ((SqlChange) ((DbTypeFilterChange) change(m, "f1")).getChanges().get(0))
                    .setBody("comment on table test_v2 is 'y'"))
        );

        String baseline = MigrationChecksumAlgorithms.checksum(V2, loadOne(V2_CONTRACT));
        for (FamilyMutation family : families) {
            DbMigrationModel model = loadOne(V2_CONTRACT);
            family.mutation.accept(model);
            assertNotEquals(baseline, MigrationChecksumAlgorithms.checksum(V2, model),
                "a semantic change of family " + family.name + " must change the checksum");
        }
    }

    // ---- change-level projection ---------------------------------------

    @Test
    void testChangeProjectionKeepsIdentityAndChangeType() {
        DbMigrationModel model = loadOne(XML_DIR);
        String projection = MigrationCanonicalizer.canonicalizeChange(change(model, "s1"));

        assertTrue(projection.contains("\"id\":\"s1\""), projection);
        assertTrue(projection.contains("\"type\":\"sql\""), projection);
        assertFalse(projection.contains("\"description\""), projection);
    }

    @Test
    void testSingleChangeMutationOnlyChangesThatChangeChecksum() {
        DbMigrationModel model = loadOne(V2_CONTRACT);
        String sqlBefore = MigrationChecksumAlgorithms.changeChecksum(V2, change(model, "s1"));
        String indexBefore = MigrationChecksumAlgorithms.changeChecksum(V2, change(model, "i1"));
        String migrationBefore = MigrationChecksumAlgorithms.checksum(V2, model);

        ((SqlChange) change(model, "s1")).setBody("alter table test_v2 add column raw_col3 varchar(10)");

        assertNotEquals(sqlBefore, MigrationChecksumAlgorithms.changeChecksum(V2, change(model, "s1")),
            "the changed change must get a new checksum");
        assertEquals(indexBefore, MigrationChecksumAlgorithms.changeChecksum(V2, change(model, "i1")),
            "other changes must keep their checksum");
        assertNotEquals(migrationBefore, MigrationChecksumAlgorithms.checksum(V2, model),
            "the migration checksum must follow the changed change");
    }

    @Test
    void testChangeChecksumWithoutIdFails() {
        SqlChange change = new SqlChange();
        change.setType("sql");
        change.setBody("select 1");
        NopException e = assertThrows(NopException.class,
            () -> MigrationChecksumAlgorithms.changeChecksum(V2, change));
        assertEquals("nop.err.db-migration.change-id-required", e.getErrorCode());
    }

    // ---- legacy rows ----------------------------------------------------

    @Test
    void testLegacyChecksumRowIsWarnedAndNotCompared() {
        DbMigrationModel model = loadOne(XML_DIR);
        engine.migrate(newContext(model));
        assertEquals(1, countRows("checksum_t"));

        overwriteHistoryRow("2.0.0", "0123456789abcdef0123456789abcdef",
            LedgerChecksumVersions.LEGACY_UNKNOWN);

        // content change that would fail the V2 comparison
        ((SqlChange) change(model, "s1")).setBody("insert into checksum_t (id, name) values (2, 'b')");

        CapturingEngine capturing = new CapturingEngine();
        MigrationResult result = capturing.migrate(newContext(model));

        assertEquals(1, capturing.legacyWarnings.size(),
            "skipping a legacy checksum must be observable, not silent");
        assertTrue(capturing.legacyWarnings.get(0).startsWith("2.0.0/"), capturing.legacyWarnings.toString());
        assertEquals(0, result.getRecords().size(),
            "a legacy row is neither re-executed nor failed on a checksum it can not reproduce");
        assertEquals(1, countRows("checksum_t"), "the migration must not have run again");
    }

    @Test
    void testMissingChecksumVersionIsTreatedAsLegacy() {
        DbMigrationModel model = loadOne(XML_DIR);
        engine.migrate(newContext(model));

        // a row written before the checksum_version column existed
        executeSql("update nop_db_migration_history set checksum_version = null "
            + "where version = '2.0.0'");

        CapturingEngine capturing = new CapturingEngine();
        capturing.migrate(newContext(model));

        assertEquals(1, capturing.legacyWarnings.size());
        assertTrue(capturing.legacyWarnings.get(0).endsWith("/null"), capturing.legacyWarnings.toString());
    }

    @Test
    void testUnregisteredStoredChecksumVersionFailsInsteadOfFallingBack() {
        DbMigrationModel model = loadOne(XML_DIR);
        engine.migrate(newContext(model));

        overwriteHistoryRow("2.0.0", "0123456789abcdef0123456789abcdef", "1");

        NopException e = assertThrows(NopException.class, () -> engine.migrate(newContext(model)));
        assertEquals(ERR_DB_MIGRATION_UNSUPPORTED_CHECKSUM_VERSION.getErrorCode(), e.getErrorCode());
        assertEquals("1", e.getParam(ARG_CHECKSUM_VERSION));
    }

    // ---- engine wiring --------------------------------------------------

    @Test
    void testChecksumMismatchErrorCarriesVersionStoredRecomputedAndAlgorithm() {
        DbMigrationModel model = loadOne(XML_DIR);
        engine.migrate(newContext(model));
        String stored = MigrationChecksumAlgorithms.checksum(V2, model);

        ((SqlChange) change(model, "s1")).setBody("insert into checksum_t (id, name) values (3, 'c')");
        String recomputed = MigrationChecksumAlgorithms.checksum(V2, model);

        NopException e = assertThrows(NopException.class, () -> engine.migrate(newContext(model)));
        assertEquals("nop.err.db-migration.checksum-mismatch", e.getErrorCode());
        assertEquals("2.0.0", e.getParam(ARG_VERSION));
        assertEquals(V2, e.getParam(ARG_CHECKSUM_VERSION));
        assertEquals(stored, e.getParam(ARG_EXPECTED_CHECKSUM));
        assertEquals(recomputed, e.getParam(ARG_CHECKSUM));
        assertNotEquals(stored, recomputed);
        assertTrue(e.getMessage().contains("V2"), e.getMessage());
        assertTrue(e.getMessage().contains(stored), e.getMessage());
        assertTrue(e.getMessage().contains(recomputed), e.getMessage());
    }

    @Test
    void testRepeatableMigrationReRunsWhenV2ChecksumChanges() {
        executeSql("CREATE TABLE checksum_rep (id INT PRIMARY KEY)");

        DbMigrationModel first = repeatableMigration("insert into checksum_rep values (1)");
        MigrationResult firstResult = engine.migrate(newContext(first));
        assertEquals(1, firstResult.getRecords().size());
        assertEquals(V2, firstResult.getRecords().get(0).getChecksumVersion());
        assertEquals(1, countRows("checksum_rep"));

        MigrationResult second = engine.migrate(newContext(first));
        assertEquals(0, second.getRecords().size(), "unchanged repeatable migration must be skipped");

        DbMigrationModel changed = repeatableMigration("insert into checksum_rep values (2)");
        MigrationResult third = engine.migrate(newContext(changed));
        assertEquals(1, third.getRecords().size(), "changed repeatable migration must re-run");
        assertEquals(2, countRows("checksum_rep"));
    }

    // ---- identity consistency ------------------------------------------

    @Test
    void testVersionedDescriptionMayDifferFromFileNameButVersionMustMatch() {
        // v2-contract: file ...__v2_all_elements, declared description "v2 contract coverage"
        DbMigrationModel model = loadOne(V2_CONTRACT);
        assertEquals("2.0.0", model.getVersion());
        assertEquals("v2 contract coverage", model.getDescription());
    }

    @Test
    void testVersionedDeclaredVersionMismatchIsRejected() {
        NopException e = assertThrows(NopException.class,
            () -> scanner.scan(Collections.singletonList(CHECKSUM_ROOT + "/identity/version-mismatch")));
        assertEquals(ERR_DB_MIGRATION_IDENTITY_MISMATCH.getErrorCode(), e.getErrorCode());
        assertEquals("version", e.getParam(ARG_IDENTITY_FIELD));
        assertEquals("2.0.1", e.getParam(ARG_DECLARED_VALUE));
        assertEquals("2.0.0", e.getParam(ARG_DERIVED_VALUE));
    }

    @Test
    void testRepeatableIdentityMatches() {
        DbMigrationModel model = loadOne(CHECKSUM_ROOT + "/identity/repeatable-ok");
        assertEquals("R__repeatable_ok", model.getVersion());
        assertEquals("repeatable_ok", model.getDescription());
    }

    @Test
    void testRepeatableDescriptionMismatchIsRejected() {
        NopException e = assertThrows(NopException.class, () -> scanner.scan(
            Collections.singletonList(CHECKSUM_ROOT + "/identity/repeatable-description-mismatch")));
        assertEquals(ERR_DB_MIGRATION_IDENTITY_MISMATCH.getErrorCode(), e.getErrorCode());
        assertEquals("description", e.getParam(ARG_IDENTITY_FIELD));
        assertEquals("other", e.getParam(ARG_DECLARED_VALUE));
        assertEquals("repeatable_ok", e.getParam(ARG_DERIVED_VALUE));
    }

    @Test
    void testRepeatableVersionMismatchIsRejected() {
        NopException e = assertThrows(NopException.class, () -> scanner.scan(
            Collections.singletonList(CHECKSUM_ROOT + "/identity/repeatable-version-mismatch")));
        assertEquals(ERR_DB_MIGRATION_IDENTITY_MISMATCH.getErrorCode(), e.getErrorCode());
        assertEquals("version", e.getParam(ARG_IDENTITY_FIELD));
        assertEquals("R__other", e.getParam(ARG_DECLARED_VALUE));
        assertEquals("R__repeatable_ok", e.getParam(ARG_DERIVED_VALUE));
    }

    // ---- end to end -----------------------------------------------------

    @Test
    void testXmlThenJsonSameMigrationExecutesOnlyOnce() {
        MigrationResult xmlResult = engine.migrate(newContext(XML_DIR));
        assertEquals(1, xmlResult.getRecords().size());
        assertTrue(tableExists("checksum_t"));
        assertEquals(1, countRows("checksum_t"));

        // same semantic migration, different file format: the stored V2
        // checksum matches, so it is skipped instead of re-executed
        MigrationResult jsonResult = engine.migrate(newContext(JSON_DIR));
        assertEquals(0, jsonResult.getRecords().size(),
            "the JSON form of an already applied migration must not execute again");
        assertEquals(1, countRows("checksum_t"));
    }

    @Test
    void testJsonMigrationExecutesOnItsOwn() {
        MigrationResult result = engine.migrate(newContext(JSON_DIR));
        assertEquals(1, result.getRecords().size());
        assertEquals(V2, result.getRecords().get(0).getChecksumVersion());
        assertTrue(tableExists("checksum_t"));
        assertEquals(1, countRows("checksum_t"));
    }

    // ---- helpers --------------------------------------------------------

    private DbMigrationModel loadOne(String path) {
        List<DbMigrationModel> migrations = scanner.scan(Collections.singletonList(path));
        assertEquals(1, migrations.size(), path);
        return migrations.get(0);
    }

    private MigrationContext newContext(String path) {
        MigrationContext context = newContext();
        context.setMigrationPaths(new ArrayList<>(Collections.singletonList(path)));
        return context;
    }

    private MigrationContext newContext(DbMigrationModel migration) {
        MigrationContext context = newContext();
        context.setMigrations(new ArrayList<>(Collections.singletonList(migration)));
        return context;
    }

    private MigrationContext newContext() {
        MigrationContext context = new MigrationContext();
        // this test deliberately uses the <sql> escape hatch / legacy SQL
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setInstalledBy("checksum-test");
        return context;
    }

    private void overwriteHistoryRow(String version, String checksum, String checksumVersion) {
        MigrationHistoryManager history = new MigrationHistoryManager(jdbcTemplate, "default");
        MigrationRecord row = history.getMigrationByVersion(version);
        row.setChecksum(checksum);
        row.setChecksumVersion(checksumVersion);
        history.recordMigration(row);
    }

    private static DbMigrationModel repeatableMigration(String sql) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion("R__checksum_rep");
        migration.setDescription("repeatable checksum");
        SqlChange change = new SqlChange();
        change.setId("c1");
        change.setType("sql");
        change.setBody(sql);
        List<DbChangeModel> changeset = new ArrayList<>();
        changeset.add(change);
        migration.setChangeset(changeset);
        return migration;
    }

    private static DbChangeModel change(DbMigrationModel model, String id) {
        for (DbChangeModel change : model.getChangeset()) {
            if (id.equals(change.getId())) {
                return change;
            }
        }
        throw new AssertionError("no change with id " + id);
    }

    private static ColumnDefinition column(CreateTableChange table, String name) {
        for (ColumnDefinition column : table.getColumns()) {
            if (name.equals(column.getName())) {
                return column;
            }
        }
        throw new AssertionError("no column " + name);
    }

    private static class FamilyMutation {
        final String name;
        final Consumer<DbMigrationModel> mutation;

        FamilyMutation(String name, Consumer<DbMigrationModel> mutation) {
            this.name = name;
            this.mutation = mutation;
        }
    }

    /**
     * Captures the legacy-checksum warning: the warning is the only observable
     * signal of the D8 skip, and the module has no logback test binding.
     */
    private static class CapturingEngine extends MigrationEngine {
        final List<String> legacyWarnings = new ArrayList<>();

        @Override
        protected void warnLegacyChecksum(String version, String checksumVersion) {
            legacyWarnings.add(version + "/" + checksumVersion);
        }
    }
}
