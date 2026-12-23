/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.api.BeforeImage;
import io.nop.db.migration.api.BeforeImageKey;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.OrmTestSupport;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_KEY;
import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_BEFORE_IMAGE_UNREADABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code capture-before-image} policy matrix (plan D7) and the three-valued provider
 * contract (plan D4/D5).
 */
class TestBeforeImagePolicy extends BeforeImageTestSupport {

    // ------------------------------------------------------------------
    // policy
    // ------------------------------------------------------------------

    @Test
    void testPolicyMatrix() {
        // requirement NONE is never captured, whatever the policy or reversibility
        for (BeforeImageCapturePolicy policy : BeforeImageCapturePolicy.values()) {
            for (Reversibility reversibility : Reversibility.values()) {
                assertFalse(policy.selects(BeforeImageRequirement.NONE, reversibility),
                        policy + "/NONE/" + reversibility);
            }
        }
        // never
        for (Reversibility reversibility : Reversibility.values()) {
            assertFalse(BeforeImageCapturePolicy.NEVER.selects(
                    BeforeImageRequirement.STRUCTURE_AND_DATA, reversibility), reversibility.name());
        }
        // destructive (default): every non-lossless declaration, never EXACT
        assertFalse(BeforeImageCapturePolicy.DESTRUCTIVE.selects(
                BeforeImageRequirement.STRUCTURE, Reversibility.EXACT));
        assertTrue(BeforeImageCapturePolicy.DESTRUCTIVE.selects(
                BeforeImageRequirement.STRUCTURE, Reversibility.CONDITIONAL));
        assertTrue(BeforeImageCapturePolicy.DESTRUCTIVE.selects(
                BeforeImageRequirement.DATA, Reversibility.LOSSY));
        assertTrue(BeforeImageCapturePolicy.DESTRUCTIVE.selects(
                BeforeImageRequirement.STRUCTURE_AND_DATA, Reversibility.IMPOSSIBLE));
        // always: every declared requirement, including EXACT
        assertTrue(BeforeImageCapturePolicy.ALWAYS.selects(
                BeforeImageRequirement.STRUCTURE, Reversibility.EXACT));
        assertTrue(BeforeImageCapturePolicy.ALWAYS.selects(
                BeforeImageRequirement.DATA, Reversibility.CONDITIONAL));
    }

    @Test
    void testDefaultPolicyIsDestructive() {
        assertEquals(BeforeImageCapturePolicy.DESTRUCTIVE,
                new MigrationContext().getCaptureBeforeImage());
        assertEquals(BeforeImageCapturePolicy.DESTRUCTIVE,
                new MigrationEntryConfig().getCaptureBeforeImagePolicy());
    }

    @Test
    void testUnknownPolicyIsATypedConfigError() {
        NopException error = assertThrows(NopException.class,
                () -> BeforeImageCapturePolicy.parse("sometimes",
                        MigrationEntryConfig.CONFIG_CAPTURE_BEFORE_IMAGE));
        assertEquals(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID.getErrorCode(), error.getErrorCode());
        assertEquals(MigrationEntryConfig.CONFIG_CAPTURE_BEFORE_IMAGE, error.getParam(ARG_CONFIG_KEY));
        assertEquals("sometimes", error.getParam(ARG_CONFIG_VALUE));
    }

    @Test
    void testWithJdbcTemplateCopiesTheBeforeImageSettings() {
        MigrationContext context = newContext(List.of());
        context.setCaptureBeforeImage(BeforeImageCapturePolicy.ALWAYS);
        context.setBeforeImageLimits(new BeforeImageLimits(7, 99, 50));
        MigrationContext copy = context.withJdbcTemplate(jdbcTemplate);
        assertSame(context.getOrmTemplate(), copy.getOrmTemplate());
        assertEquals(BeforeImageCapturePolicy.ALWAYS, copy.getCaptureBeforeImage());
        assertEquals(7, copy.getBeforeImageLimits().getMaxRows());
        assertEquals(99, copy.getBeforeImageLimits().getMaxBytes());
        assertEquals(50, copy.getBeforeImageLimits().getClobCapacityBytes());
    }

    // ------------------------------------------------------------------
    // provider: three-valued, ledger-only
    // ------------------------------------------------------------------

    @Test
    void testProviderIsThreeValuedAndNeverNull() {
        MigrationContext context = newContext(List.of());
        LedgerBeforeImageProvider provider = new LedgerBeforeImageProvider(store);
        BeforeImageKey key = new BeforeImageKey(VERSION, 1, "c1");
        NopDbMigrationChange row = insertChangeRow(VERSION, 1, "c1", "updateData", "RUNNING");

        // legacy row: no header at all
        BeforeImage legacy = provider.lookup(key, BeforeImageRequirement.DATA);
        assertEquals(BeforeImage.Status.NOT_CAPTURED, legacy.getStatus());
        assertTrue(legacy.getReason().contains("legacy"));
        assertFalse(legacy.satisfies(BeforeImageRequirement.DATA));

        String content = io.nop.db.migration.core.BeforeImageDocumentCodec.encode(sampleDocument("c1"));
        store.updateBeforeImage(row, "CAPTURED", "DATA", null, content);
        BeforeImage captured = provider.lookup(key, BeforeImageRequirement.DATA);
        assertEquals(BeforeImage.Status.CAPTURED, captured.getStatus());
        assertEquals(BeforeImageRequirement.DATA, captured.getCaptured());
        assertTrue(captured.satisfies(BeforeImageRequirement.DATA));
        assertFalse(captured.satisfies(BeforeImageRequirement.STRUCTURE_AND_DATA));

        store.updateBeforeImage(row, "NOT_CAPTURED", null, "the policy did not select it", null);
        BeforeImage notCaptured = provider.lookup(key, BeforeImageRequirement.DATA);
        assertEquals(BeforeImage.Status.NOT_CAPTURED, notCaptured.getStatus());
        assertEquals("the policy did not select it", notCaptured.getReason());

        store.updateBeforeImage(row, "UNREADABLE", null, "corrupt store", null);
        BeforeImage unreadable = provider.lookup(key, BeforeImageRequirement.DATA);
        assertEquals(BeforeImage.Status.UNREADABLE, unreadable.getStatus());
        assertEquals("corrupt store", unreadable.getReason());
    }

    @Test
    void testProviderIgnoresTheCurrentCapturePolicy() {
        NopDbMigrationChange row = insertChangeRow(VERSION, 1, "c1", "updateData", "RUNNING");
        store.updateBeforeImage(row, "NOT_CAPTURED", null, "captured under destructive", null);

        // the policy of the current command is ALWAYS, but a stored image is never
        // reinterpreted: the provider answers from the ledger content alone
        MigrationContext context = newContext(List.of());
        context.setCaptureBeforeImage(BeforeImageCapturePolicy.ALWAYS);
        BeforeImage answer = new LedgerBeforeImageProvider(store)
                .lookup(new BeforeImageKey(VERSION, 1, "c1"), BeforeImageRequirement.DATA);
        assertEquals(BeforeImage.Status.NOT_CAPTURED, answer.getStatus());
        assertEquals("captured under destructive", answer.getReason());
    }

    @Test
    void testProviderReadsOnlyTheLedgerBeforeImageColumns() {
        NopDbMigrationChange row = insertChangeRow(VERSION, 1, "c1", "updateData", "RUNNING");
        store.updateBeforeImage(row, "CAPTURED", "DATA", null,
                BeforeImageDocumentCodec.encode(sampleDocument("c1")));

        List<String> sqlTexts = new ArrayList<>();
        IJdbcTemplate recording = recordingTemplate(sqlTexts);
        MigrationLedgerStore recordingStore = new MigrationLedgerStore(recording, QS);
        BeforeImage answer = new LedgerBeforeImageProvider(recordingStore)
                .lookup(new BeforeImageKey(VERSION, 1, "c1"), BeforeImageRequirement.DATA);
        assertEquals(BeforeImage.Status.CAPTURED, answer.getStatus());

        assertFalse(sqlTexts.isEmpty(), "the provider really queried the ledger");
        for (String sql : sqlTexts) {
            String upper = sql.toUpperCase();
            assertTrue(upper.contains("NOP_DB_MIGRATION_CHANGE"), sql);
            assertTrue(upper.contains("BEFORE_IMAGE_STATUS"), sql);
            assertFalse(upper.contains(BIZ_TABLE.toUpperCase()),
                    "the provider never reads the current business table: " + sql);
            assertFalse(upper.contains("BEFORE_IMAGE ") || upper.contains("BEFORE_IMAGE,"),
                    "the header read never selects the content CLOB: " + sql);
        }
    }

    @Test
    void testUnknownVersionOrCorruptContentIsUnreadable() {
        NopDbMigrationChange row = insertChangeRow(VERSION, 1, "c1", "updateData", "RUNNING");
        LedgerBeforeImageProvider provider = new LedgerBeforeImageProvider(store);
        BeforeImageKey key = new BeforeImageKey(VERSION, 1, "c1");

        store.updateBeforeImage(row, "CAPTURED", "DATA", null, "not json");
        NopException corrupt = assertThrows(NopException.class, () -> provider.readDocument(key));
        assertEquals(ERR_DB_MIGRATION_BEFORE_IMAGE_UNREADABLE.getErrorCode(), corrupt.getErrorCode());

        store.updateBeforeImage(row, "CAPTURED", "DATA", null,
                BeforeImageDocumentCodec.encode(sampleDocument("c1"))
                        .replace("\"formatVersion\":1", "\"formatVersion\":99"));
        NopException unknown = assertThrows(NopException.class, () -> provider.readDocument(key));
        assertEquals(ERR_DB_MIGRATION_BEFORE_IMAGE_UNREADABLE.getErrorCode(), unknown.getErrorCode());
        assertTrue(unknown.getMessage().contains("formatVersion"), unknown.getMessage());

        store.updateBeforeImage(row, "CAPTURED", "DATA", null,
                BeforeImageDocumentCodec.encode(sampleDocument("other-change")));
        NopException identity = assertThrows(NopException.class, () -> provider.readDocument(key));
        assertEquals(ERR_DB_MIGRATION_BEFORE_IMAGE_UNREADABLE.getErrorCode(), identity.getErrorCode());
    }

    @Test
    void testRepeatedHeaderMustAgreeWithTheColumns() {
        NopDbMigrationChange row = insertChangeRow(VERSION, 1, "c1", "updateData", "RUNNING");
        LedgerBeforeImageProvider provider = new LedgerBeforeImageProvider(store);
        BeforeImageKey key = new BeforeImageKey(VERSION, 1, "c1");

        String agreeing = BeforeImageDocumentCodec.encode(io.nop.db.migration.api.BeforeImageDocument
                .newBuilder(BeforeImageDocumentCodec.FORMAT_VERSION, VERSION, 1, "c1", "updateData")
                .declaredHeader("CAPTURED", "DATA", null)
                .aspect(io.nop.db.migration.api.BeforeImageAspect.captured("table.columns", "ID"))
                .build());
        store.updateBeforeImage(row, "CAPTURED", "DATA", null, agreeing);
        assertEquals("ID", provider.readDocument(key).aspectValue("table.columns"));

        String disagreeing = BeforeImageDocumentCodec.encode(io.nop.db.migration.api.BeforeImageDocument
                .newBuilder(BeforeImageDocumentCodec.FORMAT_VERSION, VERSION, 1, "c1", "updateData")
                .declaredHeader("NOT_CAPTURED", "DATA", null)
                .aspect(io.nop.db.migration.api.BeforeImageAspect.captured("table.columns", "ID"))
                .build());
        store.updateBeforeImage(row, "CAPTURED", "DATA", null, disagreeing);
        assertThrows(NopException.class, () -> provider.readDocument(key));
    }
}
