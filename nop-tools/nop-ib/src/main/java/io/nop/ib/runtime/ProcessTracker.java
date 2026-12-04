package io.nop.ib.runtime;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Child-process tracker keyed by canonical repo root (design 09 §三, DF-06/DF-12).
 * Lives in the leaf {@code io.nop.ib.runtime} package so {@code compile},
 * {@code junit}, {@code tasks}, and {@code service} all share it without package
 * cycles.
 */
public final class ProcessTracker {

    private ProcessTracker() {
    }

    /** canonical root -> live processes (concurrent set per root). */
    private static final Map<Path, Set<Process>> LIVE = new ConcurrentHashMap<>();

    private static Path canonical(Path root) {
        if (root == null)
            return Path.of("").toAbsolutePath().normalize();
        try {
            return root.toRealPath();
        } catch (Exception e) {
            return root.toAbsolutePath().normalize();
        }
    }

    public static void register(Path root, Process process) {
        LIVE.computeIfAbsent(canonical(root), k -> ConcurrentHashMap.newKeySet()).add(process);
    }

    public static void unregister(Path root, Process process) {
        Set<Process> set = LIVE.get(canonical(root));
        if (set != null)
            set.remove(process);
    }

    /**
     * Tree-kills one process: descendants first ({@code destroyForcibly} on
     * each), then the process itself. Returns true if the process was alive.
     */
    public static boolean killProcessTree(Process process) {
        if (process == null)
            return false;
        boolean wasAlive = process.isAlive();
        try {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (Exception ignored) {
            // best-effort descendant walk
        }
        process.destroyForcibly();
        return wasAlive;
    }

    /**
     * Tree-kills every live registered process of {@code root}: descendants
     * first, then the process itself. Returns how many direct processes were killed.
     */
    public static int killAll(Path root) {
        Set<Process> set = LIVE.get(canonical(root));
        if (set == null)
            return 0;
        int killed = 0;
        for (Process p : set) {
            // audit Watch (02 report, plan 2602): unregister AFTER the kill result —
            // removing first under-reported liveInfo when destroyForcibly failed
            if (killProcessTree(p))
                killed++;
            set.remove(p);
        }
        return killed;
    }

    public static Map<String, Object> liveInfo(Path root) {
        Set<Process> set = LIVE.get(canonical(root));
        List<Long> pids = new ArrayList<>();
        int alive = 0;
        if (set != null) {
            for (Process p : set) {
                if (p.isAlive()) {
                    alive++;
                    pids.add(p.pid());
                }
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("childProcesses", alive);
        m.put("pids", pids);
        return m;
    }
}
