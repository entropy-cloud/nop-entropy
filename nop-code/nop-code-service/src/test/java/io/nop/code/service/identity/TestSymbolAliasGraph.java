package io.nop.code.service.identity;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.nop.code.service.identity.SymbolAliasGraph.AliasEdge;
import io.nop.code.service.identity.SymbolAliasGraph.Conflict;
import io.nop.code.service.identity.SymbolAliasGraph.Resolution;
import io.nop.code.service.identity.SymbolAliasGraph.Revival;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestSymbolAliasGraph {

    private static final long NOW = 1_800_000_000_000L;
    private static final long DAY = 24L * 60 * 60 * 1000;

    private static AliasEdge edge(String oldKey, String newKey) {
        return new AliasEdge(oldKey, newKey, SymbolAliasGraph.STATUS_ACTIVE, null);
    }

    @Test
    void transitiveClosureFollowsChains() {
        Resolution resolution = SymbolAliasGraph.resolve(
                List.of(edge("A", "B"), edge("B", "C"), edge("C", "D")), List.of("A", "B", "C", "D"), NOW);
        assertTrue(!resolution.hasConflicts());
        assertEquals("D", resolution.resolved().get("A"));
        assertEquals("D", resolution.resolved().get("B"));
        assertEquals("D", resolution.resolved().get("C"));
        assertEquals("D", resolution.resolved().get("D"));
    }

    @Test
    void oneKeyWithTwoTargetsIsAConflict() {
        Resolution resolution = SymbolAliasGraph.resolve(
                List.of(edge("A", "B"), edge("A", "C")), List.of("A"), NOW);
        assertTrue(resolution.hasConflicts());
        Conflict conflict = resolution.conflicts().get(0);
        assertEquals("A", conflict.oldKey());
        assertEquals(List.of("B", "C"), conflict.targets());
        assertEquals("multiple-targets", conflict.reason());
    }

    @Test
    void cycleIsAConflictNotAnInfiniteLoop() {
        Resolution resolution = SymbolAliasGraph.resolve(
                List.of(edge("A", "B"), edge("B", "A")), List.of("A"), NOW);
        assertTrue(resolution.hasConflicts());
        assertEquals("cycle", resolution.conflicts().get(0).reason());
    }

    @Test
    void expiredAndInvalidAliasesAreIgnored() {
        AliasEdge expired = new AliasEdge("A", "B", SymbolAliasGraph.STATUS_ACTIVE, NOW - 1);
        AliasEdge invalid = new AliasEdge("A", "C", SymbolAliasGraph.STATUS_INVALID, null);
        Resolution resolution = SymbolAliasGraph.resolve(List.of(expired, invalid), List.of("A"), NOW);
        assertEquals("A", resolution.resolved().get("A"));
        assertTrue(!resolution.hasConflicts());
    }

    @Test
    void revivalInsideWindowReusesTheId() {
        Revival revival = SymbolAliasGraph.decideRevival("v1|key", "symbol-1", NOW - 10 * DAY, NOW, 30, Set.of());
        assertEquals(SymbolAliasGraph.OUTCOME_REVIVED, revival.outcome());
        assertEquals("v1|key", revival.key());
        assertEquals("symbol-1", revival.symbolId());
    }

    @Test
    void revivalOutsideWindowBumpsTheOrdinal() {
        String key = io.nop.code.core.identity.SymbolKeyBuilder.create()
                .language("JAVA").kind("METHOD").declaringTypeFqn("com.foo.Bar").memberName("run")
                .occurrenceOrdinal(0).build().encode();
        Revival revival = SymbolAliasGraph.decideRevival(key, "symbol-1", NOW - 31 * DAY, NOW, 30, Set.of());
        assertEquals(SymbolAliasGraph.OUTCOME_RENEWED, revival.outcome());
        assertNull(revival.symbolId());
        assertNotEquals(key, revival.key());
        assertEquals(1, io.nop.code.core.identity.SymbolKey.parse(revival.key()).getOccurrenceOrdinal());
    }

    @Test
    void revivalOutsideWindowSkipsAlreadyTakenKeys() {
        String key = io.nop.code.core.identity.SymbolKeyBuilder.create()
                .language("JAVA").kind("METHOD").declaringTypeFqn("com.foo.Bar").memberName("run")
                .occurrenceOrdinal(0).build().encode();
        String bumpedOnce = io.nop.code.core.identity.SymbolKey.parse(key).withOccurrenceOrdinal(1).encode();
        Revival revival = SymbolAliasGraph.decideRevival(key, "symbol-1", NOW - 31 * DAY, NOW, 30,
                Set.of(bumpedOnce));
        assertEquals(2, io.nop.code.core.identity.SymbolKey.parse(revival.key()).getOccurrenceOrdinal());
    }

    @Test
    void zeroWindowDisablesRevival() {
        Map<String, String> resolved = SymbolAliasGraph.resolve(List.of(edge("A", "B")), List.of("A"), NOW).resolved();
        assertEquals("B", resolved.get("A"));
        String key = io.nop.code.core.identity.SymbolKeyBuilder.create()
                .language("JAVA").kind("METHOD").declaringTypeFqn("com.foo.Bar").memberName("run")
                .occurrenceOrdinal(0).build().encode();
        Revival revival = SymbolAliasGraph.decideRevival(key, "symbol-1", NOW, NOW, 0, Set.of());
        assertEquals(SymbolAliasGraph.OUTCOME_RENEWED, revival.outcome());
    }
}
