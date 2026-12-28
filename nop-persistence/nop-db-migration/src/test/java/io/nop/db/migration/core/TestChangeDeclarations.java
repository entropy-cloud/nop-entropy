/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.DdlKind;
import io.nop.db.migration.api.DdlRendering;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.HandlerKind;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The static declaration matrix (D5/D6) and the DDL rendering ratchet (D3).
 *
 * <p>Every change type must declare every classification explicitly; there is
 * no optimistic default and no {@code UNKNOWN}/unclassified entry. The
 * transitional DDL rendering set is a separate ratchet: it is pinned here and
 * may only shrink when WI15 delivers a template tag.</p>
 */
class TestChangeDeclarations {

    /**
     * The adjudicated classification of D6 for all 18 change types.
     */
    private static final Map<String, ChangeDeclarations> EXPECTED = expected();

    /**
     * Transitional DDL rendering ratchet. WI15 plan 2677 Phase 3 rewired every
     * structural handler to the nop-orm input-model entries, so the ratchet has
     * shrunk to empty (it may only shrink; it must never grow again).
     */
    private static final Map<String, String> TRANSITIONAL_DDL = transitionalDdl();

    @Test
    void testEveryChangeTypeDeclaresTheAdjudicatedClassification() {
        MigrationHandlerRegistry registry = new MigrationEngine().getHandlerRegistry();

        assertEquals(new TreeSet<>(ChangeTypes.ALL), new TreeSet<>(EXPECTED.keySet()),
                "the matrix must cover exactly the twenty change types");
        for (Map.Entry<String, ChangeDeclarations> entry : EXPECTED.entrySet()) {
            String changeType = entry.getKey();
            ChangeDeclarations expected = entry.getValue();
            ChangeDeclarations actual = registry.get(changeType).getDeclarations();
            assertEquals(expected.getGuardKind(), actual.getGuardKind(), changeType + " guardKind");
            assertEquals(expected.getReplayClass(), actual.getReplayClass(), changeType + " replayClass");
            assertEquals(expected.getAtomicity(), actual.getAtomicity(), changeType + " atomicity");
            assertEquals(expected.getReversibility(), actual.getReversibility(), changeType + " reversibility");
            assertEquals(expected.getInverseChangeType(), actual.getInverseChangeType(),
                    changeType + " inverseChangeType");
            assertEquals(expected.getBeforeImageRequirement(), actual.getBeforeImageRequirement(),
                    changeType + " beforeImageRequirement");
            assertEquals(expected.getReversibility() != Reversibility.IMPOSSIBLE,
                    registry.get(changeType).getInverseGenerator() != null,
                    changeType + " inverseGenerator (IMPOSSIBLE ⇔ no generator)");
            assertFalse(actual.getReplayClass() == ReplayClass.REPLAY_SAFE,
                    changeType + " may only declare REPLAY_SAFE with an idempotency proof");
        }
    }

    @Test
    void testTransitionalDdlRenderingRatchet() {
        MigrationHandlerRegistry registry = new MigrationEngine().getHandlerRegistry();

        Map<String, String> actual = new TreeMap<>();
        for (String changeType : ChangeTypes.ALL) {
            IMigrationChangeHandler handler = registry.get(changeType);
            DdlRendering rendering = handler.getDdlRendering();
            assertNotNull(rendering, changeType);
            if (rendering.isTransitional()) {
                actual.put(changeType, rendering.getTargetTag());
            }
        }

        assertEquals(new TreeMap<>(TRANSITIONAL_DDL), actual,
                "the transitional DDL rendering set is a ratchet pinned to the plan list: "
                        + "adding or removing an entry must fail until WI15 delivers the tag");
        assertTrue(actual.isEmpty(),
                "WI15 plan 2677 Phase 3 rewired every structural handler to DdlSqlCreator:"
                        + " the ratchet is closed");
    }

    @Test
    void testEveryDdlTypeDeclaresItsRenderingSource() {
        MigrationHandlerRegistry registry = new MigrationEngine().getHandlerRegistry();

        for (String changeType : ChangeTypes.ALL) {
            IMigrationChangeHandler handler = registry.get(changeType);
            boolean isDdl = DdlKind.forChangeType(changeType) != null;
            assertEquals(isDdl, handler.getDdlRendering().isApplicable(),
                    changeType + ": exactly the structural DDL changes declare a DDL rendering source");
            assertEquals(HandlerKind.NATIVE, handler.getKind(),
                    changeType + ": no transitional handler may remain");
            assertNotNull(handler.getDeclarations(), changeType);
        }
    }

    @Test
    void testExplicitTagToChangeTypeMapping() {
        // the four tags whose names differ from the change type are mapped
        // explicitly; nothing infers them from a class name
        Map<String, String> renamed = new LinkedHashMap<>();
        renamed.put("insert", ChangeTypes.INSERT_DATA);
        renamed.put("update", ChangeTypes.UPDATE_DATA);
        renamed.put("delete", ChangeTypes.DELETE_DATA);
        renamed.put("custom", ChangeTypes.CUSTOM_CHANGE);
        for (Map.Entry<String, String> entry : renamed.entrySet()) {
            assertEquals(entry.getValue(), ChangeTypes.forTag(entry.getKey()), entry.getKey());
        }
        for (String changeType : ChangeTypes.ALL) {
            if (!renamed.containsKey(changeType)) {
                assertEquals(changeType, ChangeTypes.forTag(changeType));
            }
        }
        assertNull(ChangeTypes.forTag(null));
    }

    @Test
    void testNoHandlerConstructsAnEqlStatement() throws Exception {
        java.util.List<String> offenders = new java.util.ArrayList<>();
        try (java.util.stream.Stream<java.nio.file.Path> files =
                     java.nio.file.Files.walk(TestZeroBareJdbcSourceScan.realSourceRoot())) {
            for (java.nio.file.Path file : files
                    .filter(java.nio.file.Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .collect(java.util.stream.Collectors.toList())) {
                if ("EqlStatement.java".equals(file.getFileName().toString())) {
                    continue;
                }
                String source = java.nio.file.Files.readString(file, java.nio.charset.StandardCharsets.UTF_8);
                if (source.contains("new EqlStatement(")) {
                    offenders.add(file.getFileName().toString());
                }
            }
        }
        // WI18 Phase 1: EqlHandler is the single EQL producer (D1); every other
        // handler must stay away from the statement kind
        assertTrue(offenders.isEmpty() || offenders.equals(java.util.List.of("EqlHandler.java")),
                "only the WI18 EqlHandler producer may construct an Eql statement: " + offenders);
    }

    @Test
    void testEveryStructuralDdlTypeIsDdlSqlCreatorBacked() {
        MigrationHandlerRegistry registry = new MigrationEngine().getHandlerRegistry();

        Set<String> structuralDdl = Set.of(
                ChangeTypes.CREATE_TABLE, ChangeTypes.DROP_TABLE, ChangeTypes.RENAME_TABLE,
                ChangeTypes.RENAME_COLUMN, ChangeTypes.ADD_COLUMN, ChangeTypes.DROP_COLUMN,
                ChangeTypes.ALTER_COLUMN, ChangeTypes.CREATE_INDEX, ChangeTypes.DROP_INDEX,
                ChangeTypes.CREATE_VIEW, ChangeTypes.DROP_VIEW);
        for (String changeType : ChangeTypes.ALL) {
            DdlRendering rendering = registry.get(changeType).getDdlRendering();
            if (rendering.isApplicable() && !rendering.isTransitional()) {
                assertTrue(structuralDdl.contains(changeType),
                        "only structural DDL changes are DdlSqlCreator-backed: " + changeType);
                assertNull(rendering.getTargetTag());
            }
        }
        for (String changeType : structuralDdl) {
            DdlRendering rendering = registry.get(changeType).getDdlRendering();
            assertTrue(rendering.isApplicable() && !rendering.isTransitional(),
                    "structural DDL change must be DdlSqlCreator-backed: " + changeType);
        }
    }

    private static Map<String, ChangeDeclarations> expected() {
        Map<String, ChangeDeclarations> map = new LinkedHashMap<>();
        map.put(ChangeTypes.CREATE_TABLE, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.LOSSY, ChangeTypes.DROP_TABLE,
                BeforeImageRequirement.NONE));
        map.put(ChangeTypes.DROP_TABLE, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.IMPOSSIBLE, null,
                BeforeImageRequirement.STRUCTURE_AND_DATA));
        map.put(ChangeTypes.RENAME_TABLE, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.EXACT, ChangeTypes.RENAME_TABLE,
                BeforeImageRequirement.NONE));
        map.put(ChangeTypes.RENAME_COLUMN, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.EXACT, ChangeTypes.RENAME_COLUMN,
                BeforeImageRequirement.NONE));
        map.put(ChangeTypes.ADD_COLUMN, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.LOSSY, ChangeTypes.DROP_COLUMN,
                BeforeImageRequirement.NONE));
        map.put(ChangeTypes.DROP_COLUMN, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL, ChangeTypes.ADD_COLUMN,
                BeforeImageRequirement.STRUCTURE_AND_DATA));
        map.put(ChangeTypes.ALTER_COLUMN, declaration(GuardKind.NONE, ReplayClass.TRANSACTIONAL_ONLY,
                Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL, ChangeTypes.ALTER_COLUMN,
                BeforeImageRequirement.STRUCTURE));
        map.put(ChangeTypes.CREATE_INDEX, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.EXACT, ChangeTypes.DROP_INDEX,
                BeforeImageRequirement.NONE));
        map.put(ChangeTypes.DROP_INDEX, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL, ChangeTypes.CREATE_INDEX,
                BeforeImageRequirement.STRUCTURE));
        map.put(ChangeTypes.CREATE_VIEW, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.EXACT, ChangeTypes.DROP_VIEW,
                BeforeImageRequirement.NONE));
        map.put(ChangeTypes.DROP_VIEW, declaration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL, ChangeTypes.CREATE_VIEW,
                BeforeImageRequirement.STRUCTURE));
        map.put(ChangeTypes.SQL, declaration(GuardKind.NONE, ReplayClass.MANUAL,
                Atomicity.MULTI_STATEMENT, Reversibility.IMPOSSIBLE, null,
                BeforeImageRequirement.NONE));
        map.put(ChangeTypes.INSERT_DATA, declaration(GuardKind.NONE, ReplayClass.NON_REPLAYABLE,
                Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL, ChangeTypes.DELETE_DATA,
                BeforeImageRequirement.DATA));
        map.put(ChangeTypes.UPDATE_DATA, declaration(GuardKind.NONE, ReplayClass.NON_REPLAYABLE,
                Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL, ChangeTypes.UPDATE_DATA,
                BeforeImageRequirement.DATA));
        map.put(ChangeTypes.DELETE_DATA, declaration(GuardKind.NONE, ReplayClass.NON_REPLAYABLE,
                Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL, ChangeTypes.INSERT_DATA,
                BeforeImageRequirement.DATA));
        map.put(ChangeTypes.CUSTOM_CHANGE, declaration(GuardKind.NONE, ReplayClass.MANUAL,
                Atomicity.MULTI_STATEMENT, Reversibility.IMPOSSIBLE, null,
                BeforeImageRequirement.NONE));
        // WI23 Phase 2: declared-reversible — the script is its own inverse type, the
        // generator wraps <compensate>; a script without compensate yields the typed
        // "no compensate" evidence (D4)
        map.put(ChangeTypes.SCRIPT, declaration(GuardKind.NONE, ReplayClass.MANUAL,
                Atomicity.MULTI_STATEMENT, Reversibility.EXACT, ChangeTypes.SCRIPT,
                BeforeImageRequirement.NONE));
        map.put(ChangeTypes.EQL, declaration(GuardKind.NONE, ReplayClass.NON_REPLAYABLE,
                Atomicity.SINGLE_STATEMENT, Reversibility.IMPOSSIBLE, null,
                BeforeImageRequirement.NONE));
        // the wrapper floor: the nested set is sql/customChange, both MULTI and
        // IMPOSSIBLE, so the constant equals the nested maximum (F14)
        map.put(ChangeTypes.DB_TYPE_FILTER, declaration(GuardKind.NONE, ReplayClass.MANUAL,
                Atomicity.MULTI_STATEMENT, Reversibility.IMPOSSIBLE, null,
                BeforeImageRequirement.NONE));
        map.put(ChangeTypes.LOAD_DATA, declaration(GuardKind.NONE, ReplayClass.NON_REPLAYABLE,
                Atomicity.MULTI_STATEMENT, Reversibility.EXACT, ChangeTypes.LOAD_DATA,
                BeforeImageRequirement.NONE));
        map.put(ChangeTypes.SQL_FILE, declaration(GuardKind.NONE, ReplayClass.MANUAL,
                Atomicity.MULTI_STATEMENT, Reversibility.IMPOSSIBLE, null,
                BeforeImageRequirement.NONE));
        return map;
    }

    private static Map<String, String> transitionalDdl() {
        return new LinkedHashMap<>();
    }

    private static ChangeDeclarations declaration(GuardKind guardKind, ReplayClass replayClass,
                                                  Atomicity atomicity, Reversibility reversibility,
                                                  String inverseChangeType,
                                                  BeforeImageRequirement beforeImageRequirement) {
        return new ChangeDeclarations(guardKind, replayClass, atomicity, reversibility,
                inverseChangeType, beforeImageRequirement);
    }
}
