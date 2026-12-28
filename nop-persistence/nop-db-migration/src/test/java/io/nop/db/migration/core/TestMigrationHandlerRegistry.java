/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.TreeSet;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ORDER;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHANGE_TYPE_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The single handler table (D1/F11) and the transitional ratchet (D1/F15).
 */
class TestMigrationHandlerRegistry {

    /**
     * Phase 2 end state: every change type is a native handler. The ratchet may
     * only shrink, so this set is empty and must stay empty.
     */
    private static final Set<String> TRANSITIONAL = Set.of();

    @Test
    void testAllTwentyChangeTypesAreRegisteredFromDayOne() {
        MigrationHandlerRegistry registry = new MigrationEngine().getHandlerRegistry();

        assertEquals(ChangeTypes.ALL, registry.getChangeTypes());
        assertEquals(21, registry.size());
        for (String changeType : ChangeTypes.ALL) {
            assertNotNull(registry.get(changeType), changeType);
        }
    }

    @Test
    void testInternalInverseHandlersAreResolvableButNotPartOfThePublicMatrix() {
        MigrationHandlerRegistry registry = new MigrationEngine().getHandlerRegistry();

        assertEquals(Set.of(InverseDataChange.TYPE_UPDATE, InverseDataChange.TYPE_DELETE,
                        InverseDataChange.TYPE_INSERT), registry.getInternalChangeTypes(),
                "the internal inverse-operation handlers share the registry");
        for (String internal : registry.getInternalChangeTypes()) {
            assertNotNull(registry.get(internal), internal);
            assertFalse(ChangeTypes.ALL.contains(internal), internal);
            assertFalse(registry.getChangeTypes().contains(internal),
                    "an internal type is never part of the public change matrix: " + internal);
        }
        assertEquals(21, registry.size(), "the public size stays twenty-one");
    }

    @Test
    void testTransitionalRatchetIsEmptyAndOnlyShrinks() {
        MigrationHandlerRegistry registry = new MigrationEngine().getHandlerRegistry();

        assertEquals(new TreeSet<>(TRANSITIONAL), new TreeSet<>(registry.getTransitionalTypes()),
                "the transitional set is a ratchet pinned to the plan list: it may only shrink");
        assertTrue(registry.getTransitionalTypes().isEmpty(),
                "Phase 2 migrated every change type: no transitional handler may remain");
        assertEquals(21, registry.getChangeTypes().size() - registry.getTransitionalTypes().size(),
                "all twenty-one types are native");
    }

    @Test
    void testEveryHandlerDeclaresCompleteClassifications() {
        MigrationHandlerRegistry registry = new MigrationEngine().getHandlerRegistry();

        for (String changeType : ChangeTypes.ALL) {
            IMigrationChangeHandler handler = registry.get(changeType);
            ChangeDeclarations declarations = handler.getDeclarations();
            assertNotNull(declarations, changeType);
            assertNotNull(declarations.getGuardKind(), changeType + " guardKind");
            assertNotNull(declarations.getReplayClass(), changeType + " replayClass");
            assertNotNull(declarations.getAtomicity(), changeType + " atomicity");
            assertNotNull(declarations.getReversibility(), changeType + " reversibility");
            assertNotNull(declarations.getBeforeImageRequirement(), changeType + " beforeImage");
            if (declarations.getReversibility() == Reversibility.IMPOSSIBLE) {
                assertNull(declarations.getInverseChangeType(), changeType + " must not fake an inverse");
            } else {
                assertNotNull(declarations.getInverseChangeType(), changeType + " must declare its inverse");
            }
        }
    }

    @Test
    void testNoReplaySafeProducerWithoutEvidence() {
        MigrationHandlerRegistry registry = new MigrationEngine().getHandlerRegistry();

        for (String changeType : ChangeTypes.ALL) {
            assertNotEquals(ReplayClass.REPLAY_SAFE, registry.get(changeType).getDeclarations().getReplayClass(),
                    changeType + " may only declare REPLAY_SAFE with an idempotency proof");
        }
    }

    @Test
    void testBlankChangeTypeIsTyped() {
        MigrationHandlerRegistry registry = new MigrationEngine().getHandlerRegistry();

        NopException error = assertThrows(NopException.class,
                () -> registry.require("  ", "1.0.0", 3, "change-1"));
        assertEquals(ERR_DB_MIGRATION_CHANGE_TYPE_REQUIRED.getErrorCode(), error.getErrorCode());
        assertEquals("change-1", error.getParam(ARG_CHANGE_ID));
        assertEquals(3, error.getParam(ARG_CHANGE_ORDER));
        assertEquals("1.0.0", error.getParam(ARG_VERSION));
    }

    @Test
    void testUnknownChangeTypeCarriesIdentity() {
        MigrationHandlerRegistry registry = new MigrationEngine().getHandlerRegistry();

        NopException error = assertThrows(NopException.class,
                () -> registry.require("notAChange", "2.0.0", 7, "change-7"));
        assertEquals(ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE.getErrorCode(), error.getErrorCode());
        assertEquals("notAChange", error.getParam(ARG_CHANGE_TYPE));
        assertEquals("change-7", error.getParam(ARG_CHANGE_ID));
        assertEquals(7, error.getParam(ARG_CHANGE_ORDER));
        assertEquals("2.0.0", error.getParam(ARG_VERSION));
    }

    @Test
    void testRegistryRejectsAnIncompleteDeclaration() {
        MigrationHandlerRegistry registry = new MigrationHandlerRegistry();
        IMigrationChangeHandler incomplete = new TestHandlers.FixedHandler("incomplete",
                new ChangeDeclarations(null, ReplayClass.MANUAL,
                        io.nop.db.migration.api.Atomicity.MULTI_STATEMENT, Reversibility.IMPOSSIBLE,
                        null, io.nop.db.migration.api.BeforeImageRequirement.NONE));

        NopException error = assertThrows(NopException.class, () -> registry.register(incomplete));
        assertEquals("nop.err.db-migration.invalid-handler-declaration", error.getErrorCode());
        assertTrue(error.getMessage().contains("guardKind"), error.getMessage());
    }
}
