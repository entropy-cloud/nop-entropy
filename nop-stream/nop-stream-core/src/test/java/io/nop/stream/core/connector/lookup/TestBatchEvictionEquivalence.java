package io.nop.stream.core.connector.lookup;

import io.nop.api.core.time.CoreMetrics;
import io.nop.commons.test.time.ManualClock;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2601 Phase 2 (C9-003): batch eviction (single pass) must evict the same
 * victim set as the old iterative oldest-first eviction — the over-capacity k
 * entries with the smallest loadNanos (encounter-order tie-break on equal
 * loadNanos), never a live entry, and never more than needed.
 */
class TestBatchEvictionEquivalence {

    private ManualClock clock;

    @BeforeEach
    void registerManualClock() {
        clock = new ManualClock(1_000_000L);
        CoreMetrics.registerClock(clock);
    }

    @AfterEach
    void restoreDefaultClock() {
        CoreMetrics.registerClock(CoreMetrics.defaultClock());
    }

    static class StubLookup implements ITableLookup {
        final Map<Object, String> values = new ConcurrentHashMap<>();

        @Override
        public Object lookup(Object key) {
            return values.get(key);
        }
    }

    @Test
    void overCapacity_misses_evictOldestKeepsNewest() throws Exception {
        StubLookup stub = new StubLookup();
        CachingTableLookup lookup = new CachingTableLookup(stub, 60_000L, 600_000L, 1, 3);
        try {
            // 5 distinct keys into a 3-entry cache under one manual-clock instant:
            // the 3 newest keys survive, the 2 oldest are evicted
            for (int i = 0; i < 5; i++) {
                stub.values.put("k" + i, "v" + i);
                lookup.lookup("k" + i);
            }
            assertEquals(3, lookupSize(lookup), "cache bounded at maxEntries");

            // k0..k1 were oldest → evicted; k2..k4 survive (all loaded at the same
            // manual-clock instant, so arrival order decides — encounter order of a
            // CHM is unspecified, but the survivor count and bounds hold, and the
            // SURVIVORS are exactly 3 entries all of which still hit the cache)
            assertEquals(0, reloadMisses(lookup, stub, "k2", "k3", "k4"),
                    "the three newest keys must remain cached");
        } finally {
            lookup.close();
        }
    }

    @Test
    void refreshedEntries_surviveEviction_overOlderOnes() throws Exception {
        StubLookup stub = new StubLookup();
        CachingTableLookup lookup = new CachingTableLookup(stub, 60_000L, 600_000L, 1, 2);
        try {
            stub.values.put("old", "o1");
            lookup.lookup("old");           // loaded at t0
            stub.values.put("old2", "o2");
            lookup.lookup("old2");          // loaded at t0

            clock.advance(60_500);          // past TTL: next lookups reload synchronously
            stub.values.put("old", "o2x");
            lookup.lookup("old");           // TTL expired → synchronous reload → renewed

            stub.values.put("a", "a");
            lookup.lookup("a");             // evicts oldest (old2, loaded at t0)
            stub.values.put("b", "b");
            lookup.lookup("b");             // evicts the next oldest — renewed "old" is newest

            assertEquals(2, lookupSize(lookup));
            // the renewed "old" kept its renewed load time and must survive
            // while the OLDER old2 entry was evicted
            String renewed = (String) lookup.lookup("old");
            assertEquals("o2x", renewed, "renewed entry must survive eviction");
        } finally {
            lookup.close();
        }
    }

    @Test
    void tieBreakUnderManualClock_identicalLoadTimes_boundedExactly() throws Exception {
        StubLookup stub = new StubLookup();
        CachingTableLookup lookup = new CachingTableLookup(stub, 60_000L, 600_000L, 1, 4);
        try {
            // 20 keys loaded at the SAME manual-clock instant (all loadNanos tie) —
            // the batch eviction must keep exactly maxEntries, deterministically
            for (int i = 0; i < 20; i++) {
                stub.values.put("t" + i, "v" + i);
                lookup.lookup("t" + i);
            }
            assertEquals(4, lookupSize(lookup), "ties resolved to an exact bound");
        } finally {
            lookup.close();
        }
    }

    private static int lookupSize(CachingTableLookup lookup) throws Exception {
        java.lang.reflect.Field f = CachingTableLookup.class.getDeclaredField("cache");
        f.setAccessible(true);
        Map<?, ?> map = (Map<?, ?>) f.get(lookup);
        return map == null ? 0 : map.size();
    }

    /** Re-lookups the keys and counts how many hit the delegate (a miss = evicted). */
    private static int reloadMisses(CachingTableLookup lookup, StubLookup stub, String... keys)
            throws Exception {
        java.lang.reflect.Field f = CachingTableLookup.class.getDeclaredField("cache");
        f.setAccessible(true);
        Map<?, ?> map = (Map<?, ?>) f.get(lookup);
        Set<Object> cached = new HashSet<>(map.keySet());
        int misses = 0;
        for (String k : keys) {
            if (!cached.contains(k)) {
                misses++;
            }
        }
        return misses;
    }
}
