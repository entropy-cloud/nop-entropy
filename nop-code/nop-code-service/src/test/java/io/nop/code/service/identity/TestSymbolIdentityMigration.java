package io.nop.code.service.identity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.nop.code.service.identity.SymbolIdentityMigration.Ambiguous;
import io.nop.code.service.identity.SymbolIdentityMigration.Match;
import io.nop.code.service.identity.SymbolIdentityMigration.Plan;
import io.nop.code.service.identity.SymbolIdentityMigration.SymbolView;
import io.nop.code.service.identity.SymbolIdentityMigration.Tombstone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Legacy snapshot reconciliation: conservation (every old symbol in exactly one bucket),
 * no double-claiming of a new symbol, ambiguity kept for humans, and reason derivation.
 */
class TestSymbolIdentityMigration {

    private static SymbolView view(String id, String key, String qn, String name, String kind,
                                   String file, String signature) {
        return new SymbolView(id, key, qn, name, kind, file, signature, null);
    }

    private static SymbolView viewed(String id, String key, String qn, String name, String kind,
                                     String file, String signature, String fingerprint) {
        return new SymbolView(id, key, qn, name, kind, file, signature, fingerprint);
    }

    @Test
    void everyOldSymbolLandsInExactlyOneBucket() {
        List<SymbolView> oldSymbols = List.of(
                view("o1", "k1", "a.A.run", "run", "METHOD", "A.java", "run(int)"),
                view("o2", "k2", "a.A.run", "run", "METHOD", "A.java", "run(String)"),
                view("o3", "k3", "a.A.gone", "gone", "METHOD", "A.java", "gone()"),
                view("o4", "k4", "a.B.x", "x", "FIELD", "B.java", null));
        List<SymbolView> newSymbols = List.of(
                view("n1", "k1", "a.A.run", "run", "METHOD", "A.java", "run(int)"),
                view("n2", "k2", "a.A.run", "run", "METHOD", "A.java", "run(String)"));

        Plan plan = SymbolIdentityMigration.match(oldSymbols, newSymbols);
        assertEquals(2, plan.matches().size());
        assertEquals(2, plan.tombstones().size());
        assertEquals(0, plan.ambiguous().size());
        assertTrue(plan.isConserved(oldSymbols.size()));

        Set<String> oldIds = new HashSet<>();
        for (Match match : plan.matches()) assertTrue(oldIds.add(match.oldSymbol().id()));
        for (Tombstone tombstone : plan.tombstones()) assertTrue(oldIds.add(tombstone.oldSymbol().id()));
        for (Ambiguous ambiguous : plan.ambiguous()) assertTrue(oldIds.add(ambiguous.oldSymbol().id()));
        assertEquals(oldSymbols.size(), oldIds.size(), "each old id appears exactly once");
    }

    @Test
    void oneNewSymbolCannotBeClaimedTwice() {
        List<SymbolView> oldSymbols = List.of(
                view("o1", "k1", "a.A.run", "run", "METHOD", "A.java", null),
                view("o2", "k2", "a.A.run", "run", "METHOD", "A.java", null));
        List<SymbolView> newSymbols = List.of(view("n1", "k1", "a.A.run", "run", "METHOD", "A.java", null));

        Plan plan = SymbolIdentityMigration.match(oldSymbols, newSymbols);
        assertEquals(1, plan.matches().size());
        assertEquals(1, plan.tombstones().size());
        assertEquals(0, plan.ambiguous().size());
        assertTrue(plan.isConserved(oldSymbols.size()));
    }

    @Test
    void severalCandidatesStayAmbiguousInsteadOfBeingMerged() {
        List<SymbolView> oldSymbols = List.of(view("o1", "k1", "a.A.run", "run", "METHOD", "A.java", null));
        List<SymbolView> newSymbols = List.of(
                view("n1", "k1", "a.A.run", "run", "METHOD", "A.java", "run(int)"),
                view("n2", "k2", "a.A.run", "run", "METHOD", "A.java", "run(String)"));

        Plan plan = SymbolIdentityMigration.match(oldSymbols, newSymbols);
        assertEquals(0, plan.matches().size());
        assertEquals(1, plan.ambiguous().size());
        assertEquals(2, plan.ambiguous().get(0).candidates().size());
        assertTrue(plan.isConserved(oldSymbols.size()));
    }

    @Test
    void reasonsDistinguishMoveRenameAndSamePlaceKeyChange() {
        Plan moved = SymbolIdentityMigration.match(
                List.of(view("o1", "k1", "a.A.run", "run", "METHOD", "A.java", null)),
                List.of(view("n1", "k2", "a.A.run", "run", "METHOD", "B.java", null)));
        assertEquals(SymbolAliasGraph.REASON_MOVE, moved.matches().get(0).reason());

        Plan renamed = SymbolIdentityMigration.match(
                List.of(view("o1", "k1", "a.A.old", "run", "METHOD", "A.java", null)),
                List.of(view("n1", "k2", "a.A.neww", "run", "METHOD", "A.java", null)));
        assertEquals(SymbolAliasGraph.REASON_RENAME, renamed.matches().get(0).reason());

        Plan samePlace = SymbolIdentityMigration.match(
                List.of(view("o1", "k1", "a.A.run", "run", "METHOD", "A.java", null)),
                List.of(view("n1", "k2", "a.A.run", "run", "METHOD", "A.java", null)));
        assertEquals(SymbolIdentityRegistry.REASON_MIGRATION, samePlace.matches().get(0).reason());
    }

    @Test
    void fingerprintOutranksNameAndIsHighConfidence() {
        Plan plan = SymbolIdentityMigration.match(
                List.of(viewed("o1", "k1", "a.A.old", "old", "METHOD", "A.java", null, "fp-1")),
                List.of(viewed("n1", "k2", "a.B.new", "new", "METHOD", "B.java", null, "fp-1")));
        assertEquals(1, plan.matches().size());
        assertFalse(plan.matches().get(0).lowConfidence());
        assertEquals(SymbolAliasGraph.REASON_MOVE, plan.matches().get(0).reason());
        assertEquals(1, plan.confirmed().size());
        assertEquals(0, plan.proposals().size());
    }

    @Test
    void nameOnlyMatchIsAProposalNotAnAppliedAlias() {
        Plan plan = SymbolIdentityMigration.match(
                List.of(view("o1", "k1", "a.A.old", "run", "METHOD", "A.java", null)),
                List.of(view("n1", "k2", "a.B.other", "run", "METHOD", "B.java", null)));
        assertEquals(1, plan.matches().size());
        assertTrue(plan.matches().get(0).lowConfidence());
        assertEquals(1, plan.proposals().size());
        assertEquals(0, plan.confirmed().size());
        assertTrue(plan.isConserved(1));
    }

    @Test
    void emptySnapshotIsTriviallyConserved() {
        Plan plan = SymbolIdentityMigration.match(new ArrayList<>(), new ArrayList<>());
        assertTrue(plan.isConserved(0));
        assertFalse(plan.ambiguous().iterator().hasNext());
    }
}
