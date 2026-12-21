package io.nop.ib.runtime;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ProcessTracker entry recycling: unregistering the last live process of a root
 * must remove the root's entry from the static LIVE map, so a long-lived shared
 * service does not accumulate one empty set per project root forever. A root
 * with remaining live processes keeps its entry.
 */
class TestProcessTrackerRecycle {

    @SuppressWarnings("unchecked")
    private static Map<Path, Set<Process>> liveMap() throws Exception {
        Field f = ProcessTracker.class.getDeclaredField("LIVE");
        f.setAccessible(true);
        return (Map<Path, Set<Process>>) f.get(null);
    }

    private static Process spawn() throws Exception {
        return new ProcessBuilder("sleep", "30").start();
    }

    @Test
    void unregisteringLastProcessRecyclesTheRootEntry() throws Exception {
        Path root = Files.createTempDirectory("ib-pt-recycle");
        Path key = root.toRealPath();
        Process p = spawn();
        try {
            ProcessTracker.register(root, p);
            assertTrue(liveMap().containsKey(key), "register must create the root entry");
            ProcessTracker.unregister(root, p);
            assertFalse(liveMap().containsKey(key),
                    "last unregister must recycle the empty root entry from the static map");
        } finally {
            ProcessTracker.killProcessTree(p);
        }
    }

    @Test
    void rootWithLiveProcessKeepsItsEntryAfterAnotherProcessUnregisters() throws Exception {
        Path root = Files.createTempDirectory("ib-pt-keep");
        Path key = root.toRealPath();
        Process p1 = spawn();
        Process p2 = spawn();
        try {
            ProcessTracker.register(root, p1);
            ProcessTracker.register(root, p2);
            ProcessTracker.unregister(root, p1);
            assertTrue(liveMap().containsKey(key),
                    "root entry must survive while p2 is still registered");
            assertEquals(1, ProcessTracker.killAll(root));
            assertEquals(0, liveMap().get(key).size(),
                    "killAll killed and removed the last live process");
        } finally {
            ProcessTracker.unregister(root, p2);
            ProcessTracker.killProcessTree(p1);
            ProcessTracker.killProcessTree(p2);
        }
        assertFalse(liveMap().containsKey(key), "last unregister must recycle the entry");
    }
}
