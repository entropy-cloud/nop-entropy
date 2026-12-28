package io.nop.ib.junit;

import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;
import io.nop.ib.util.AtomicFiles;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Adaptive per-class fork timeout (plan 2698 WI-IB1): per
 * {@code moduleArtifactId + testClass} wall-time history in
 * {@code <repoRoot>/.nop-ib/test-fork-budget.json}. The watchdog budget is
 * {@code clamp(maxObservedMs × safetyFactor, floor, ceiling)} — no history is
 * byte-identical to today's flat {@code forkTimeout()} behavior.
 *
 * <p>Not ratchet-up-only (correction C4/C-4): observations older than
 * {@link #OBSERVATION_WINDOW_MS} (7 days) are ignored, and a poisoned max
 * (one pathological run) decays after {@link #FAST_GREEN_STREAK} consecutive
 * successes under 50% of the budget (halved per streak).
 *
 * <p>Concurrency: static per-repoRoot lock (correction C3/C-5); cross-process
 * races are a tolerated benign lost-update (atomic replace via
 * {@link AtomicFiles#writeString}).
 */
public final class ForkBudgetStore {
    static final String STATE_FILE = "test-fork-budget.json";
    public static final double DEFAULT_SAFETY_FACTOR = 3.0;
    /** correction C-4: observations older than this are ignored. */
    public static final long OBSERVATION_WINDOW_MS = 7L * 24L * 3600L * 1000L;
    /** consecutive fast greens before the stored max halves. */
    public static final int FAST_GREEN_STREAK = 3;

    private static final Map<Path, Object> PATH_LOCKS = new ConcurrentHashMap<>();

    private final Path repoRoot;
    private final Path file;
    private Map<String, Map<String, Object>> entries;

    private ForkBudgetStore(Path repoRoot) {
        this.repoRoot = repoRoot.toAbsolutePath().normalize();
        this.file = this.repoRoot.resolve(".nop-ib").resolve(STATE_FILE);
        this.entries = readEntries();
    }

    public static ForkBudgetStore load(Path repoRoot) {
        return new ForkBudgetStore(repoRoot);
    }

    private static double safetyFactor() {
        String raw = System.getProperty("nop.ib.forkTimeoutSafetyFactor");
        double f = raw == null || raw.isBlank() ? Double.NaN : Double.parseDouble(raw);
        if (f <= 0 || Double.isNaN(f))
            f = DEFAULT_SAFETY_FACTOR;
        return f;
    }

    /** Current wall-time entry point. */
    public long budgetFor(String module, String cls, long floorMs, long ceilingMs) {
        return budgetForAt(module, cls, floorMs, ceilingMs, System.currentTimeMillis());
    }

    /** Budget computation with an injectable clock (test seam). */
    public long budgetForAt(String module, String cls, long floorMs, long ceilingMs,
                            long nowMs) {
        synchronized (lock()) {
            Map<String, Object> e = entries.get(key(module, cls));
            if (e == null)
                return floorMs;
            long observedAt = ((Number) e.getOrDefault("lastObservedAt", 0L)).longValue();
            if (observedAt <= 0 || nowMs - observedAt > OBSERVATION_WINDOW_MS)
                return floorMs; // stale history is ignored, not ratcheted forever
            long maxObserved = ((Number) e.getOrDefault("maxObservedMs", 0L)).longValue();
            if (maxObserved <= 0)
                return floorMs;
            long budget = Math.round(maxObserved * safetyFactor());
            return Math.max(floorMs, Math.min(ceilingMs, budget));
        }
    }

    /** Records one successful completion wall time (current clock). */
    public void recordSuccess(String module, String cls, long elapsedMs) {
        observe(module, cls, elapsedMs, System.currentTimeMillis());
    }

    /** Observation with an injectable clock (test seam). */
    public void observe(String module, String cls, long elapsedMs, long nowMs) {
        if (elapsedMs <= 0)
            return;
        synchronized (lock()) {
            String key = key(module, cls);
            Map<String, Object> e = entries.computeIfAbsent(key,
                    k -> new LinkedHashMap<>());
            long maxObserved = ((Number) e.getOrDefault("maxObservedMs", 0L)).longValue();
            long budgetNow = e.get("lastObservedAt") == null ? 0L
                    : Math.round(maxObserved * safetyFactor());
            // fast-green streak: successes well under half the current budget
            int greens = elapsedMs * 2 < budgetNow && budgetNow > 0
                    ? ((Number) e.getOrDefault("fastGreens", 0)).intValue() + 1
                    : 0;
            if (greens >= FAST_GREEN_STREAK) {
                // poisoned-max decay: halve the stored max, restart the streak
                maxObserved = Math.max(1L, maxObserved / 2);
                greens = 0;
            }
            if (elapsedMs > maxObserved)
                maxObserved = elapsedMs;
            e.put("maxObservedMs", maxObserved);
            e.put("lastSuccessMs", elapsedMs);
            e.put("lastObservedAt", nowMs);
            e.put("fastGreens", greens);
            save();
        }
    }

    private static String key(String module, String cls) {
        return module + "|" + cls;
    }

    private Object lock() {
        return PATH_LOCKS.computeIfAbsent(repoRoot, k -> new Object());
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
