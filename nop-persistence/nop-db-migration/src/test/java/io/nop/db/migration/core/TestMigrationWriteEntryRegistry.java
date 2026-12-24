/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.ledger.MigrationLedgerUpgrade;
import io.nop.db.migration.api.IMigrationEngine;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reflection coverage of the write-entry registration (D8): every public method of the two
 * classes exposing writing entries is explicitly classified as command (must hold the
 * whole-command lock) or non-command (whitelisted with a reason). An unregistered public
 * method fails here instead of being silently treated as a non-command.
 */
class TestMigrationWriteEntryRegistry {

    private static final List<Class<?>> WRITING_ENTRY_OWNERS =
            List.of(MigrationEngine.class, MigrationLedgerUpgrade.class);

    @Test
    void testEveryPublicMethodIsRegistered() {
        List<String> unregistered = new ArrayList<>();
        for (Class<?> owner : WRITING_ENTRY_OWNERS) {
            for (Method method : owner.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers()) || method.isSynthetic() || method.isBridge()) {
                    continue;
                }
                if (MigrationWriteEntryRegistry.find(method) == null) {
                    unregistered.add(method.toString());
                }
            }
        }
        assertTrue(unregistered.isEmpty(),
                "every public method must be classified as command or non-command: " + unregistered);
    }

    @Test
    void testEveryRegisteredEntryIsALivePublicMethod() throws Exception {
        for (MigrationWriteEntryRegistry.Entry entry : MigrationWriteEntryRegistry.entries()) {
            Method method = entry.getOwner().getMethod(entry.getMethodName(),
                    entry.getParameterTypes().toArray(new Class<?>[0]));
            assertTrue(Modifier.isPublic(method.getModifiers()), entry.toString());
            assertSame(entry, MigrationWriteEntryRegistry.find(method),
                    "the registry entry must match the live method: " + entry);
        }
    }

    @Test
    void testEveryEntryHasAKindAndAReason() {
        for (MigrationWriteEntryRegistry.Entry entry : MigrationWriteEntryRegistry.entries()) {
            assertNotNull(entry.getKind(), entry.toString());
            assertNotNull(entry.getReason(), entry.toString());
            assertFalse(entry.getReason().trim().isEmpty(), entry.toString());
        }
    }

    @Test
    void testCommandEntriesAreExactlyTheKnownWholeCommandWriteEntries() {
        Set<String> commands = new TreeSet<>();
        for (MigrationWriteEntryRegistry.Entry entry : MigrationWriteEntryRegistry.entries()) {
            if (entry.isCommand()) {
                commands.add(entry.toString());
            }
        }
        assertEquals(new TreeSet<>(Set.of(
                "MigrationEngine#migrate(MigrationContext) [COMMAND]",
                "MigrationEngine#migrateDryRun(MigrationContext) [COMMAND]",
                "MigrationEngine#baseline(String, boolean, MigrationContext) [COMMAND]",
                "MigrationEngine#rollback(DbMigrationModel, MigrationContext) [COMMAND]",
                "MigrationEngine#rollback(RollbackSelection, MigrationContext) [COMMAND]",
                "MigrationEngine#rollback(String, MigrationContext) [COMMAND]",
                "MigrationEngine#repair(MigrationRepairRequest, MigrationContext) [COMMAND]",
                "MigrationEngine#upgradeLedger(LedgerUpgradeOptions, MigrationContext) [COMMAND]",
                "MigrationLedgerUpgrade#upgrade(IDialect, LedgerUpgradeOptions) [COMMAND]")), commands,
                "adding or removing a command requires an explicit decision here");
    }

    @Test
    void testEveryFacadeMethodIsRegisteredAndOnlyThePreviewIsANonCommand() throws Exception {
        for (Method facadeMethod : IMigrationEngine.class.getDeclaredMethods()) {
            Method implementation = MigrationEngine.class.getMethod(
                    facadeMethod.getName(), facadeMethod.getParameterTypes());
            assertNotNull(MigrationWriteEntryRegistry.find(implementation),
                    "every facade method must be registered: " + implementation);
            if ("planRollback".equals(facadeMethod.getName())
                    || "validate".equals(facadeMethod.getName())
                    || "info".equals(facadeMethod.getName())
                    || "plan".equals(facadeMethod.getName())) {
                assertFalse(MigrationWriteEntryRegistry.isCommand(implementation),
                        "the read-only entries take no whole-command lock: " + implementation);
            } else {
                assertTrue(MigrationWriteEntryRegistry.isCommand(implementation),
                        "a facade command is a writing entry and must be registered: " + implementation);
            }
        }
    }

    @Test
    void testNonCommandEntriesAreWhitelistedWithAReason() {
        for (Class<?> owner : WRITING_ENTRY_OWNERS) {
            for (MigrationWriteEntryRegistry.Entry entry : MigrationWriteEntryRegistry.entriesOf(owner)) {
                if (!entry.isCommand()) {
                    assertFalse(entry.getReason().trim().isEmpty(),
                            "a non-command is a whitelist entry and needs a reason: " + entry);
                }
            }
        }
    }
}
