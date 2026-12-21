package io.nop.code.service.identity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.nop.code.core.identity.SymbolKey;

/**
 * Pure alias/tombstone resolution for symbol identity.
 *
 * <p>Aliases are directed edges {@code oldKey -> newKey}. Resolution takes the transitive
 * closure, but a key with more than one outgoing target is a conflict: the same entity
 * would get two identities, so the caller must fail loud and queue it for a human. A
 * tombstone is a deleted symbol's key retained with its original id; a key that reappears
 * within the retention window revives that id, outside it the ordinal is bumped so the
 * new declaration gets a fresh identity and the lineage is recorded as an alias.
 */
public final class SymbolAliasGraph {
    public static final String OUTCOME_NEW = "NEW";
    public static final String OUTCOME_REVIVED = "REVIVED";
    public static final String OUTCOME_RENEWED = "RENEWED";

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_CONFLICT = "CONFLICT";
    public static final String STATUS_INVALID = "INVALID";
    public static final String STATUS_REVIVED = "REVIVED";

    public static final String REASON_RENAME = "RENAME";
    public static final String REASON_MOVE = "MOVE";
    public static final String REASON_MERGE = "MERGE";
    public static final String REASON_SPLIT = "SPLIT";
    public static final String REASON_DELETE = "DELETE";
    public static final String REASON_REVIVE = "REVIVE";

    private static final long DAY_MS = 24L * 60 * 60 * 1000;

    private SymbolAliasGraph() {
    }

    /** One alias row as seen by resolution; {@code validTo} is epoch millis or null. */
    public record AliasEdge(String oldKey, String newKey, String status, Long validTo) {
        public boolean isActive(long now) {
            if (newKey == null || newKey.isEmpty())
                return false;
            if (!STATUS_ACTIVE.equals(status) && !STATUS_REVIVED.equals(status))
                return false;
            return validTo == null || validTo > now;
        }
    }

    /** One old key with several live targets (including cycles). */
    public record Conflict(String oldKey, List<String> targets, String reason) {
    }

    /** Resolution result: key -> final key for every input key, plus conflicts (fail loud). */
    public record Resolution(Map<String, String> resolved, List<Conflict> conflicts) {
        public boolean hasConflicts() {
            return !conflicts.isEmpty();
        }
    }

    /** Revival decision for one key that has a tombstone. */
    public record Revival(String outcome, String key, String symbolId) {
    }

    public static Resolution resolve(Collection<AliasEdge> edges, Collection<String> keys, long now) {
        Map<String, List<String>> graph = new LinkedHashMap<>();
        for (AliasEdge edge : edges) {
            if (!edge.isActive(now))
                continue;
            graph.computeIfAbsent(edge.oldKey(), k -> new ArrayList<>()).add(edge.newKey());
        }

        List<Conflict> conflicts = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : graph.entrySet()) {
            List<String> targets = new ArrayList<>(new LinkedHashSet<>(entry.getValue()));
            if (targets.size() > 1)
                conflicts.add(new Conflict(entry.getKey(), targets, "multiple-targets"));
        }

        Map<String, String> resolved = new LinkedHashMap<>();
        for (String key : keys) {
            if (resolved.containsKey(key))
                continue;
            String current = key;
            Set<String> seen = new LinkedHashSet<>();
            seen.add(current);
            while (true) {
                List<String> targets = graph.get(current);
                if (targets == null || targets.isEmpty())
                    break;
                List<String> distinct = new ArrayList<>(new LinkedHashSet<>(targets));
                if (distinct.size() > 1)
                    break; // conflict already recorded
                String next = distinct.get(0);
                if (!seen.add(next)) {
                    conflicts.add(new Conflict(key, new ArrayList<>(seen), "cycle"));
                    break;
                }
                current = next;
            }
            resolved.put(key, current);
        }
        // deduplicate conflicts by (oldKey, targets)
        Map<String, Conflict> unique = new LinkedHashMap<>();
        for (Conflict conflict : conflicts)
            unique.putIfAbsent(conflict.oldKey() + "->" + conflict.targets(), conflict);
        return new Resolution(resolved, new ArrayList<>(unique.values()));
    }

    /**
     * Decide what to do when a key is observed again and a tombstone row exists.
     *
     * @param existingKeys keys that must not be handed out again (current symbols, live tombstones)
     * @param windowDays   retention window; 0 disables revival
     */
    public static Revival decideRevival(String symbolKey, String tombstoneSymbolId, long deletedAt,
                                        long now, int windowDays, Set<String> existingKeys) {
        if (windowDays > 0 && tombstoneSymbolId != null && now - deletedAt <= windowDays * DAY_MS) {
            return new Revival(OUTCOME_REVIVED, symbolKey, tombstoneSymbolId);
        }
        SymbolKey parsed = SymbolKey.parse(symbolKey);
        int ordinal = parsed.getOccurrenceOrdinal() + 1;
        String candidate;
        do {
            candidate = parsed.withOccurrenceOrdinal(ordinal++).encode();
        } while (existingKeys.contains(candidate));
        return new Revival(OUTCOME_RENEWED, candidate, null);
    }

}
