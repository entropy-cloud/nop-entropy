package io.nop.ib.runtime;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * In-process progress facts keyed by repo root (design 09 §三, DF-12).
 * Decoupled from {@code service.BuildJob}: watchers register any monitor object
 * whose intrinsic lock is notified on progress updates, keeping this package
 * strictly dependency-free.
 */
public final class ProgressRegistry {

    private ProgressRegistry() {
    }

    /** root -> latest progress snapshot (whole-map replace). */
    private static final Map<Path, Map<String, Object>> PROGRESS = new ConcurrentHashMap<>();

    /** root -> monitor objects woken via {@code notifyAll()} on progress updates. */
    private static final Map<Path, List<Object>> WATCHERS = new ConcurrentHashMap<>();

    public static void watch(Path root, Object monitor) {
        if (root == null || monitor == null)
            return;
        WATCHERS.computeIfAbsent(root, k -> new CopyOnWriteArrayList<>()).add(monitor);
    }

    public static void unwatch(Path root, Object monitor) {
        if (root == null || monitor == null)
            return;
        List<Object> list = WATCHERS.get(root);
        if (list != null) {
            list.remove(monitor);
            // audit IB-A-026 (plan 2602): a root with no remaining watchers must
            // not retain its last progress snapshot forever in the long-running
            // service — drop both when the watcher list empties
            if (list.isEmpty()) {
                WATCHERS.remove(root, list);
                PROGRESS.remove(root);
            }
        }
    }

    /**
     * Publishes a progress snapshot for {@code root} (whole-map replace, atomic)
     * and wakes every registered watcher of that root.
     */
    public static void update(Path root, Map<String, Object> snapshot) {
        if (root == null)
            return;
        PROGRESS.put(root, snapshot);
        List<Object> list = WATCHERS.get(root);
        if (list != null) {
            for (Object monitor : list) {
                synchronized (monitor) {
                    monitor.notifyAll();
                }
            }
        }
    }

    /** latest progress facts for {@code root}, or null when none published. */
    public static Map<String, Object> get(Path root) {
        return root == null ? null : PROGRESS.get(root);
    }

    /** Removes progress facts and watchers for {@code root} (test isolation / cleanup). */
    public static void clear(Path root) {
        if (root == null)
            return;
        PROGRESS.remove(root);
        WATCHERS.remove(root);
    }
}
