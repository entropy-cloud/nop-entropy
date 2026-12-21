package io.nop.ib.runtime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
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
 *
 * <p>In-memory tracking dies with the service process: a worker fork surviving a
 * service restart becomes an orphan the registry can no longer see (observed:
 * a deadlocked JUnit worker outlived two restarts by 46h). The per-root ledger
 * file {@code .nop-ib/forks.pids} (one {@code pid startEpochSecond} line per
 * live child) makes those orphans reapable: {@link #reapOrphans(Path)} kills
 * recorded-but-untracked processes, guarded by the recorded start instant so a
 * recycled PID is never killed by mistake.
 */
public final class ProcessTracker {

    private ProcessTracker() {
    }

    /** canonical root -> live processes (concurrent set per root). */
    private static final Map<Path, Set<Process>> LIVE = new ConcurrentHashMap<>();

    /** canonical root -> lock serializing ledger file read-modify-write. */
    private static final Map<Path, Object> LEDGER_LOCKS = new ConcurrentHashMap<>();

    private static Path canonical(Path root) {
        if (root == null)
            return Path.of("").toAbsolutePath().normalize();
        try {
            return root.toRealPath();
        } catch (Exception e) {
            return root.toAbsolutePath().normalize();
        }
    }

    private static Path ledgerFile(Path root) {
        return canonical(root).resolve(".nop-ib").resolve("forks.pids");
    }

    private static Object ledgerLock(Path root) {
        return LEDGER_LOCKS.computeIfAbsent(canonical(root), k -> new Object());
    }

    /** One ledger record: child pid + the start instant recorded at spawn. */
    record PidEntry(long pid, long startEpochSecond) {
    }

    private static List<PidEntry> readLedger(Path root) {
        List<PidEntry> entries = new ArrayList<>();
        Path file = ledgerFile(root);
        if (!Files.isRegularFile(file))
            return entries;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty())
                    continue;
                String[] parts = trimmed.split("\\s+");
                if (parts.length != 2)
                    continue;
                try {
                    entries.add(new PidEntry(Long.parseLong(parts[0]), Long.parseLong(parts[1])));
                } catch (NumberFormatException ignored) {
                    // skip corrupt line, keep the rest
                }
            }
        } catch (IOException ignored) {
            // unreadable ledger: behave as empty, registration re-appends
        }
        return entries;
    }

    private static void writeLedger(Path root, List<PidEntry> entries) {
        Path file = ledgerFile(root);
        try {
            Files.createDirectories(file.getParent());
            StringBuilder sb = new StringBuilder();
            for (PidEntry e : entries)
                sb.append(e.pid()).append(' ').append(e.startEpochSecond()).append('\n');
            Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // best-effort: in-memory tracking still works within the process
        }
    }

    private static void ledgerAdd(Path root, long pid) {
        long startSec = 0L;
        ProcessHandle h = ProcessHandle.of(pid).orElse(null);
        if (h != null && h.info().startInstant().isPresent())
            startSec = h.info().startInstant().get().getEpochSecond();
        synchronized (ledgerLock(root)) {
            List<PidEntry> entries = readLedger(root);
            entries.removeIf(e -> e.pid() == pid);
            entries.add(new PidEntry(pid, startSec));
            writeLedger(root, entries);
        }
    }

    private static void ledgerRemove(Path root, long pid) {
        synchronized (ledgerLock(root)) {
            List<PidEntry> entries = readLedger(root);
            entries.removeIf(e -> e.pid() == pid);
            writeLedger(root, entries);
        }
    }

    public static void register(Path root, Process process) {
        LIVE.computeIfAbsent(canonical(root), k -> ConcurrentHashMap.newKeySet()).add(process);
        try {
            ledgerAdd(canonical(root), process.pid());
        } catch (Exception ignored) {
            // ledger is best-effort; in-memory tracking remains authoritative
        }
    }

    public static void unregister(Path root, Process process) {
        Path key = canonical(root);
        // computeIfPresent is atomic per root: a concurrent register() for the
        // same root either runs before (its process keeps the set non-empty and
        // the map entry alive) or after (it re-creates the entry) — a live
        // process can never end up in a set detached from the map. Recycling the
        // empty entry keeps the long-lived shared service from accumulating one
        // map row per project root forever.
        LIVE.computeIfPresent(key, (k, set) -> {
            set.remove(process);
            return set.isEmpty() ? null : set;
        });
        try {
            ledgerRemove(key, process.pid());
        } catch (Exception ignored) {
            // best-effort
        }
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

    /** Tree-kills a bare {@link ProcessHandle} recorded only in the ledger. */
    private static boolean killHandleTree(ProcessHandle handle) {
        if (handle == null || !handle.isAlive())
            return false;
        boolean wasAlive = true;
        try {
            handle.descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (Exception ignored) {
            // best-effort descendant walk
        }
        handle.destroyForcibly();
        return wasAlive;
    }

    /** True when the handle's real start instant matches the recorded one. */
    private static boolean startMatches(ProcessHandle h, long recordedStartSec) {
        if (recordedStartSec <= 0L)
            return false;
        return h.info().startInstant()
                .map(i -> i.getEpochSecond() == recordedStartSec)
                .orElse(false);
    }

    /**
     * Tree-kills every live registered process of {@code root}: descendants
     * first, then the process itself. Ledger-only orphans (children of a dead
     * service process, unkillable by the in-memory registry) are reaped too.
     * Returns how many direct processes were killed.
     */
    public static int killAll(Path root) {
        Path key = canonical(root);
        int killed = 0;
        Set<Process> set = LIVE.get(key);
        Set<Long> trackedPids = new java.util.HashSet<>();
        if (set != null) {
            for (Process p : set) {
                // audit Watch (02 report, plan 2602): unregister AFTER the kill result —
                // removing first under-reported liveInfo when destroyForcibly failed
                if (killProcessTree(p))
                    killed++;
                trackedPids.add(p.pid());
                set.remove(p);
            }
        }
        // destroyForcibly is asynchronous: a just-killed tracked pid is still
        // momentarily alive, so the ledger reap must skip tracked pids entirely
        // (by identity, not by isAlive) or it double-counts them as orphans
        killed += reapOrphans(key, trackedPids);
        return killed;
    }

    /**
     * Kills recorded-but-untracked children of {@code root} (service restart
     * orphans). A recorded PID is only killed when its real start instant
     * matches the ledger entry — an OS-recycled PID is never touched. Returns
     * how many processes were killed.
     */
    public static int reapOrphans(Path root) {
        return reapOrphans(root, java.util.Set.of());
    }

    private static int reapOrphans(Path root, Set<Long> skipPids) {
        Path key = canonical(root);
        synchronized (ledgerLock(key)) {
            List<PidEntry> entries = readLedger(key);
            if (entries.isEmpty())
                return 0;
            int killed = 0;
            List<PidEntry> remaining = new ArrayList<>();
            for (PidEntry e : entries) {
                if (skipPids.contains(e.pid())) {
                    remaining.add(e);
                    continue;
                }
                ProcessHandle h = ProcessHandle.of(e.pid()).orElse(null);
                if (h != null && h.isAlive() && startMatches(h, e.startEpochSecond())) {
                    if (killHandleTree(h))
                        killed++;
                }
                // dead or mismatched: drop from the ledger either way
            }
            writeLedger(key, remaining);
            return killed;
        }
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
