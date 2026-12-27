/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Architecture gate A-GATE-INVENTORY: every invariant of the unified gate inventory is
 * mapped to a live test class and a {@code @Test} method, including this inventory itself.
 *
 * <p>The inventory is the single place that answers "which test enforces invariant X".
 * Deleting or renaming a gate test therefore fails here instead of silently shrinking the
 * gate surface. Resolution is reflective ({@link Class#forName} + declared methods), so an
 * entry that only exists in a document cannot satisfy the inventory.
 *
 * <p>Red proof: a synthetic inventory pointing at a missing class, a missing method or a
 * method without {@code @Test} fails.
 */
class TestArchitectureGateInventory {

    static final String CORE = "io.nop.db.migration.core.";
    static final String MODULE = "io.nop.db.migration.";

    static final String SELF_ENTRY = CORE + "TestArchitectureGateInventory#testEveryRegisteredGateExists";

    /** The unified gate inventory: 5 existing + 5 new + 1 extended, 11 gates in total. */
    static final List<Gate> GATES = List.of(
            new Gate("ZERO-JDBC-CHECKSTYLE", List.of(
                    CORE + "TestCheckstyleIllegalImport#testRealSourceTreePassesGate")),
            new Gate("ZERO-JDBC-SCAN", List.of(
                    CORE + "TestZeroBareJdbcSourceScan#testRealSourceTreePassesGate")),
            new Gate("SINGLE-DISPATCH", List.of(
                    CORE + "TestMigrationEngineRegistry#testSingleConcurrentRegistryAndNoSecondDispatchTable",
                    CORE + "TestMigrationHandlerRegistry#testAllNineteenChangeTypesAreRegisteredFromDayOne",
                    CORE + "TestNoExecutorFallback#testOnlyTheTransitionalWrapperCallsTheLegacyExecutor")),
            new Gate("WRITE-ENTRY", List.of(
                    CORE + "TestMigrationWriteEntryRegistry#testEveryPublicMethodIsRegistered")),
            new Gate("NO-SILENT-NOOP", List.of(
                    CORE + "TestNoSilentNoOp#testEveryChangeTypeFailsTypedOnItsEmptyRequiredField")),
            new Gate("DIALECT-NAME", List.of(
                    CORE + "TestDialectNameBranchBoundary#testNoUnregisteredDialectNameBranch")),
            new Gate("PACKAGE", List.of(
                    CORE + "TestModulePackageBoundaries#testHardRulesAndEdgeRatchet")),
            new Gate("GENERATED", List.of(
                    CORE + "TestGeneratedArtifactBoundary#testGeneratedMarkersLocationsAndImports")),
            new Gate("HYGIENE", List.of(
                    CORE + "TestTestSourceHygiene#testNoSkipOrRetryConstructs")),
            new Gate("ERRORCODE", List.of(
                    MODULE + "TestDbMigrationErrors#testConstantNamesMatchCodeSuffix",
                    MODULE + "TestDbMigrationErrors#testPlaceholdersMatchDeclaredArgNames")),
            new Gate("GATE-INVENTORY", List.of(SELF_ENTRY)));

    @Test
    void testEveryRegisteredGateExists() {
        assertEquals(11, GATES.size(), "the unified inventory has exactly eleven gates");
        assertEquals(11, GATES.stream().map(Gate::id).distinct().count(),
                "every gate id is unique");
        assertEquals(List.of(), checkInventory(GATES), "every gate resolves to a live @Test");
        assertTrue(GATES.stream().flatMap(gate -> gate.entries().stream())
                        .anyMatch(SELF_ENTRY::equals),
                "the inventory must include itself");
    }

    @Test
    void testSyntheticInventoryWithMissingGateFails() {
        assertFalse(checkInventory(List.of(
                new Gate("MISSING-CLASS", List.of(CORE + "NoSuchGateTest#nope")))).isEmpty(),
                "a gate pointing at a missing class must fail");

        List<String> missingMethod = checkInventory(List.of(
                new Gate("MISSING-METHOD", List.of(CORE + "TestCheckstyleIllegalImport#noSuchMethod"))));
        assertTrue(missingMethod.stream().anyMatch(v -> v.contains("noSuchMethod")),
                missingMethod.toString());

        List<String> notATest = checkInventory(List.of(
                new Gate("NOT-A-TEST", List.of(CORE + "TestZeroBareJdbcSourceScan#moduleRoot"))));
        assertTrue(notATest.stream().anyMatch(v -> v.contains("@Test")),
                notATest.toString());
    }

    @Test
    void testSyntheticInventoryWithDuplicateOrEmptyGateFails() {
        List<String> duplicate = checkInventory(List.of(
                new Gate("DUP", List.of(SELF_ENTRY)),
                new Gate("DUP", List.of(SELF_ENTRY))));
        assertTrue(duplicate.stream().anyMatch(v -> v.contains("duplicate")), duplicate.toString());

        List<String> empty = checkInventory(List.of(new Gate("EMPTY", List.of())));
        assertTrue(empty.stream().anyMatch(v -> v.contains("no entries")), empty.toString());
    }

    // ------------------------------------------------------------------
    // Checker
    // ------------------------------------------------------------------

    static List<String> checkInventory(List<Gate> gates) {
        List<String> violations = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        for (Gate gate : gates) {
            if (gate.id() == null || gate.id().isBlank()) {
                violations.add("gate without an id");
            } else if (!ids.add(gate.id())) {
                violations.add("duplicate gate id: " + gate.id());
            }
            if (gate.entries().isEmpty()) {
                violations.add("gate " + gate.id() + " has no entries");
            }
            for (String entry : gate.entries()) {
                violations.addAll(checkEntry(gate.id(), entry));
            }
        }
        return violations;
    }

    static List<String> checkEntry(String gateId, String entry) {
        List<String> violations = new ArrayList<>();
        int hash = entry.indexOf('#');
        if (hash < 0) {
            violations.add("gate " + gateId + " entry is not Class#method: " + entry);
            return violations;
        }
        String className = entry.substring(0, hash);
        String methodName = entry.substring(hash + 1);

        Class<?> clazz;
        try {
            clazz = Class.forName(className);
        } catch (ClassNotFoundException e) {
            violations.add("gate " + gateId + " points to a missing class: " + className);
            return violations;
        }

        Method method = null;
        for (Method candidate : clazz.getDeclaredMethods()) {
            if (candidate.getName().equals(methodName)) {
                method = candidate;
                break;
            }
        }
        if (method == null) {
            violations.add("gate " + gateId + " points to a missing method: " + entry);
            return violations;
        }
        if (!method.isAnnotationPresent(Test.class)) {
            violations.add("gate " + gateId + " entry is not a @Test method: " + entry);
        }
        if (method.getParameterCount() != 0) {
            violations.add("gate " + gateId + " entry takes parameters: " + entry);
        }
        return violations;
    }

    record Gate(String id, List<String> entries) {
    }
}
