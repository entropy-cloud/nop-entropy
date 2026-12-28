package io.nop.ib.junit;

import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;
import io.nop.ib.util.AtomicFiles;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Per-class quarantine (plan 2698 WI-IB1): N hard watchdog kills
 * ({@link WorkerTimeoutException} path only) of the same test class within a
 * 30-day window quarantine the class in {@code <repoRoot>/.nop-ib/
 * test-quarantine.json}. Subsequent dispatches SKIP the class (skip-not-fail:
 * these classes are green under plain Maven, so failing the ib-run verdict
 * would be a false red).
 *
 * <p>Escape hatches: {@code NOP_IB_QUARANTINE=off} / sysprop
 * {@code nop.ib.quarantine=off} disables tripping and skipping; deleting the
 * state file is the manual reset; {@link #reset(String)} clears entries
 * matching a regex.
 *
 * <p>Concurrency (correction C3/C-5): same-repoRoot jobs already serialize
 * in-process through the ProjectQueue single-thread lane; the static
 * per-repoRoot lock here is defense in depth for multi-thread access within
 * one JVM (worker dispatch threads). Cross-process CLI-vs-service races are a
 * tolerated benign lost-update (last atomic write wins).
 */
public final class QuarantineStore {
    static final String STATE_FILE = "test-quarantine.json";
    public static final int DEFAULT_THRESHOLD = 3;
    public static final long DEFAULT_WINDOW_DAYS = 30;
    /** evidence dump cap per kill: the dump is diagnostic, not a log */
    static final int MAX_DUMP_CHARS = 8192;
    static final int MAX_EVIDENCE_ENTRIES = 5;

    private static final Map<Path, Object> PATH_LOCKS = new ConcurrentHashMap<>();

    private final Path repoRoot;
    private final Path file;
    private final int threshold;
    private final long windowMs;
    private Map<String, Map<String, Object>> entries;

    private QuarantineStore(Path repoRoot, int threshold, long windowMs) {
        this.repoRoot = repoRoot.toAbsolutePath().normalize();
        this.file = this.repoRoot.resolve(".nop-ib").resolve(STATE_FILE);
        this.threshold = threshold;
        this.windowMs = windowMs;
        this.entries = readEntries();
    }

    public static QuarantineStore load(Path repoRoot) {
        int threshold = Integer.getInteger("nop.ib.quarantine.threshold", DEFAULT_THRESHOLD);
        if (threshold < 1)
            threshold = DEFAULT_THRESHOLD;
        long days = Long.getLong("nop.ib.quarantine.windowDays", DEFAULT_WINDOW_DAYS);
        if (days < 0)
            days = DEFAULT_WINDOW_DAYS;
        return new QuarantineStore(repoRoot, threshold, days * 24L * 3600L * 1000L);
    }

    /**
     * Escape hatch: env {@code NOP_IB_QUARANTINE=off} or sysprop
     * {@code nop.ib.quarantine=off} disables tripping and skipping globally.
     */
    public static boolean disabled() {
        String env = System.getenv("NOP_IB_QUARANTINE");
        if ("off".equalsIgnoreCase(env))
            return true;
        return "off".equalsIgnoreCase(System.getProperty("nop.ib.quarantine"));
    }

    /** true when the class is currently quarantined (and the feature is on). */
    public boolean shouldSkip(String cls) {
        if (disabled())
            return false;
        synchronized (lock()) {
            Map<String, Object> e = liveEntry(cls);
            return e != null
                    && ((Number) e.getOrDefault("kills", 0)).intValue() >= threshold;
        }
    }

    /**
     * Kill number this in-flight kill would become (1-based), expiring a stale
     * window first. Used by the watchdog BEFORE the kill to decide whether the
     * diagnostic thread dump is emitted (kill #1 of a window only — correction
     * C-3: diagnostic value before the class is known-bad).
     */
    public int killNumberIfKilled(String cls) {
        synchronized (lock()) {
            Map<String, Object> e = liveEntry(cls);
            return ((Number) (e == null ? Map.of() : e).getOrDefault("kills", 0))
                    .intValue() + 1;
        }
    }

    /**
     * Records one confirmed hard kill (watchdog {@code WorkerTimeoutException}
     * path). @return true when this kill CREATED the quarantine (reached the
     * threshold within the window).
     */
    public boolean recordKill(String cls, long elapsedMs, String threadDump) {
        synchronized (lock()) {
            long now = System.currentTimeMillis();
            Map<String, Object> e = liveEntry(cls);
            if (e == null) {
                e = new LinkedHashMap<>();
                e.put("windowStartMs", now);
                entries.put(cls, e);
            }
            int kills = ((Number) e.getOrDefault("kills", 0)).intValue() + 1;
            e.put("kills", kills);
            e.put("lastKillMs", now);
            e.put("elapsedMs", Math.max(0L, elapsedMs));
            var evidence = new LinkedHashMap<String, Object>();
            evidence.put("ts", now);
            evidence.put("elapsedMs", Math.max(0L, elapsedMs));
            if (threadDump != null && !threadDump.isBlank())
                evidence.put("dump", threadDump.length() > MAX_DUMP_CHARS
                        ? threadDump.substring(0, MAX_DUMP_CHARS) + "\n... (truncated)"
                        : threadDump);
            Object prev = e.get("evidence");
            if (prev instanceof Collection<?> c) {
                var kept = new java.util.ArrayList<Object>(c);
                kept.add(evidence);
                while (kept.size() > MAX_EVIDENCE_ENTRIES)
                    kept.remove(0);
                e.put("evidence", kept);
            } else {
                e.put("evidence", java.util.List.of(evidence));
            }
            boolean tripped = kills >= threshold;
            if (tripped && e.get("quarantinedAt") == null)
                e.put("quarantinedAt", now);
            save();
            return tripped;
        }
    }

    /**
     * A completed green run resets the kill counter (a fresh start of the
     * window counter), but never lifts an ACTIVE quarantine — an explicit
     * reset is required to clear one.
     */
    public void recordSuccess(String cls) {
        synchronized (lock()) {
            Map<String, Object> e = liveEntry(cls);
            if (e == null)
                return;
            if (e.get("quarantinedAt") != null)
                return; // active quarantine stays
            e.put("kills", 0);
            e.put("windowStartMs", System.currentTimeMillis());
            save();
        }
    }

    /** Clears entries whose class name matches the given regex. */
    public void reset(String pattern) {
        if (pattern == null || pattern.isBlank())
            return;
        synchronized (lock()) {
            Pattern p = Pattern.compile(pattern);
            entries.keySet().removeIf(cls -> p.matcher(cls).find());
            save();
        }
    }

    /**
     * Snapshot for the response JSON {@code quarantined} map: only the
     * requested (skipped) classes, carrying kills/window/lastKill/evidence.
     */
    public Map<String, Object> snapshot(Collection<String> classes) {
        synchronized (lock()) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (String cls : classes) {
                Map<String, Object> e = entries.get(cls);
                if (e != null)
                    out.put(cls, new LinkedHashMap<>(e));
            }
            return out;
        }
    }

    private Object lock() {
        return PATH_LOCKS.computeIfAbsent(repoRoot, k -> new Object());
    }

    /** entry with window-expiry handling: out-of-window entries are dropped. */
    private Map<String, Object> liveEntry(String cls) {
        Map<String, Object> e = entries.get(cls);
        if (e == null)
            return null;
        long start = ((Number) e.getOrDefault("windowStartMs", 0L)).longValue();
        if (windowMs >= 0 && System.currentTimeMillis() - start > windowMs) {
            entries.remove(cls);
            save();
            return null;
        }
        return e;
    }

    private Map<String, Map<String, Object>> readEntries() {
        if (!Files.isRegularFile(file))
            return new LinkedHashMap<>();
        try {
            Object parsed = JsonIn.silentParse(
                    Files.readString(file, StandardCharsets.UTF_8));
            Map<String, Object> root = JsonIn.asMapOrEmpty(parsed);
            Map<String, Map<String, Object>> out = new LinkedHashMap<>();
            for (Map.Entry<String, Object> en : root.entrySet()) {
                if (en.getValue() instanceof Map<?, ?> m) {
                    Map<String, Object> copy = new LinkedHashMap<>();
                    m.forEach((k, v) -> copy.put(String.valueOf(k), v));
                    out.put(en.getKey(), copy);
                }
            }
            return out;
        } catch (Exception e) {
            // corrupt state must not take down test dispatch: start fresh
            return new LinkedHashMap<>();
        }
    }

    private void save() {
        try {
            AtomicFiles.writeString(file, JsonOut.write(entries));
        } catch (Exception ignored) {
            // best-effort bookkeeping; never affects the run verdict
        }
    }
}
