package io.nop.ib.service;

import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Rolling on-disk execution telemetry for nop-ib, the durable answer to
 * "was ib actually effective?".
 *
 * <h3>What is recorded</h3>
 * One JSON object per completed run, appended to a JSONL segment
 * {@code <root>/.nop-ib/telemetry/jobs-NNNN.jsonl} (NNNN zero-padded, lowest
 * is current). Fields are chosen so an audit can answer, per invocation:
 * <ul>
 *   <li><b>which project</b> {@code projectDir} (repo root) + {@code cmd} + {@code args};</li>
 *   <li><b>how long</b> {@code durationMs} (run) / {@code queueWaitMs} + {@code totalMs} (service),</li>
 *   <li><b>did it fail</b> {@code exitCode} / {@code ok} / {@code cancelled} / {@code error};</li>
 *   <li><b>did it (partly) go to Maven</b> {@code outcome} + {@code fallbackReason} +
 *       {@code fastModules}/{@code delegatedModules};</li>
 *   <li><b>service-level context</b> {@code jobId}, {@code coalesced}, {@code workers},
 *       {@code agent};</li>
 *   <li><b>diagnosability</b> the retained on-disk {@code logPath}/run log, module
 *       counts and test totals.</li>
 * </ul>
 *
 * <h3>Why JSONL + rolling</h3>
 * A single grow-forever file is both unbounded and slow to re-read. JSONL appends
 * are O(1) and a reader tails the newest segment; segments roll at a byte cap so
 * each stays small, and the directory is pruned to a bounded window (max segment
 * count and/or max age), so disk use can never grow without bound.
 *
 * <p>Thread-safe. All I/O is best-effort: losing telemetry must never fail a build.
 * Package-private: the only producers are {@link ServiceCore} and
 * {@code io.nop.ib.cli.RunTelemetryBridge} (the CLI side), both in-module callers.
 */
public final class RunTelemetry {

    /** Directory under the repo root's state dir. */
    static final String DIR = "telemetry";
    static final String PREFIX = "jobs-";
    static final String SUFFIX = ".jsonl";
    private static final String DIGITS = "%04d";

    /** A segment rolls to the next one once it reaches this size. */
    static final long MAX_SEGMENT_BYTES = 2L * 1024 * 1024;
    /** Keep at most this many segments; oldest deleted beyond the window. */
    static final int MAX_SEGMENTS = 8;
    /** Delete segments older than this even if the count is under the cap. */
    static final long MAX_SEGMENT_AGE_MILLIS = 30L * 24 * 60 * 60 * 1000L;

    private final Path dir;
    private final long maxSegmentBytes;
    private final int maxSegments;
    private final long maxAgeMillis;

    /**
     * Per-directory append/read mutex. Instances are cheap and callers may
     * construct one per call (ServiceCore does), so instance-level
     * {@code synchronized} does not serialize concurrent jobs writing the same
     * repo root — the lock must be shared per directory instead. Cross-process
     * appends remain best-effort (the supported topology is a single writer per
     * root); the leading-newline guard still isolates a torn fragment.
     */
    private static final java.util.concurrent.ConcurrentHashMap<Path, Object> LOCKS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private Object lock() {
        return LOCKS.computeIfAbsent(dir.toAbsolutePath().normalize(), k -> new Object());
    }

    public RunTelemetry(Path repoRoot) {
        this.dir = repoRoot.resolve(".nop-ib").resolve(DIR);
        this.maxSegmentBytes = Long.getLong("nop.ib.telemetry.segmentBytes", MAX_SEGMENT_BYTES);
        this.maxSegments = Long.getLong("nop.ib.telemetry.maxSegments", MAX_SEGMENTS).intValue();
        this.maxAgeMillis = Long.getLong("nop.ib.telemetry.maxAgeMillis", MAX_SEGMENT_AGE_MILLIS);
    }

    /** The current (highest-numbered) segment path; not yet created when none exist. */
    Path currentSegment() {
        List<Path> segs = existingSegments();
        if (segs.isEmpty())
            return dir.resolve(PREFIX + String.format(DIGITS, 1) + SUFFIX);
        return segs.get(segs.size() - 1);
    }

    /**
     * Appends one record. Rolls first when the current segment is at or over its
     * byte cap, then prunes the window. A single record is never split across
     * segments; an oversized record simply lives alone in its segment.
     */
    public Path append(Map<String, Object> record) {
        synchronized (lock()) {
            try {
            Files.createDirectories(dir);
            Path target = currentSegment();
            if (Files.isRegularFile(target) && Files.size(target) >= maxSegmentBytes) {
                int next = segmentNumber(target) + 1;
                target = dir.resolve(PREFIX + String.format(DIGITS, next) + SUFFIX);
            }
            String line = JsonOut.write(record) + "\n";
            // a torn previous write (crash mid-append) may leave a fragment without
            // its trailing newline; without this guard the new record would be
            // concatenated onto that fragment and BOTH lines would fail to parse.
            // Prepending a newline isolates the fragment so only it is skipped.
            boolean needsLeadingNewline = false;
            if (Files.isRegularFile(target) && Files.size(target) > 0) {
                try (var raf = new java.io.RandomAccessFile(target.toFile(), "r")) {
                    raf.seek(raf.length() - 1);
                    needsLeadingNewline = raf.read() != '\n';
                }
            }
            if (needsLeadingNewline)
                line = "\n" + line;
            Files.writeString(target, line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE);
            prune();
            return target;
            } catch (IOException e) {
                // best-effort: telemetry must never fail the build; caller gets the
                // would-be path so it can still be reported
                return currentSegment();
            }
        }
    }

    /**
     * Reads the newest {@code limit} records newest-first across segments. A
     * record that fails to parse is skipped, not fatal.
     */
    public List<Map<String, Object>> tail(int limit) {
        synchronized (lock()) {
            List<Path> segs = existingSegments();
            List<Map<String, Object>> out = new ArrayList<>();
            if (limit <= 0)
                return out;
            for (int i = segs.size() - 1; i >= 0 && out.size() < limit; i--) {
                List<String> lines;
                try {
                    lines = Files.readAllLines(segs.get(i), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    continue;
                }
                for (int j = lines.size() - 1; j >= 0 && out.size() < limit; j--) {
                    Map<String, Object> parsed = parse(lines.get(j));
                    if (parsed != null)
                        out.add(parsed);
                }
            }
            return out;
        }
    }

    /**
     * Aggregate effectiveness summary over the retained window, the shape an audit
     * prints first: per-outcome and per-cmd counts, plus mean/max run duration and
     * a fail count.
     */
    public Map<String, Object> summary() {
        synchronized (lock()) {
            return summarize();
        }
    }

    private Map<String, Object> summarize() {
        List<Map<String, Object>> records = tail(Integer.MAX_VALUE);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", records.size());
        Map<String, Integer> byOutcome = new LinkedHashMap<>();
        Map<String, Integer> byCmd = new LinkedHashMap<>();
        int failures = 0, cancelled = 0, fallbacks = 0;
        long durSum = 0, durMax = 0, durCnt = 0;
        for (Map<String, Object> r : records) {
            String outcome = asString(r.get("outcome"));
            String cmd = asString(r.get("cmd"));
            byOutcome.merge(outcome.isEmpty() ? "unknown" : outcome, 1, Integer::sum);
            byCmd.merge(cmd.isEmpty() ? "unknown" : cmd, 1, Integer::sum);
            if (Boolean.TRUE.equals(r.get("cancelled")))
                cancelled++;
            Object exit = r.get("exitCode");
            if (exit instanceof Number n && n.intValue() != 0)
                failures++;
            if ("fallback".equals(outcome))
                fallbacks++;
            Object d = r.get("durationMs");
            if (d instanceof Number n && n.longValue() > 0) {
                durSum += n.longValue();
                durMax = Math.max(durMax, n.longValue());
                durCnt++;
            }
        }
        out.put("byOutcome", byOutcome);
        out.put("byCmd", byCmd);
        out.put("failures", failures);
        out.put("cancelled", cancelled);
        out.put("fallbacks", fallbacks);
        out.put("avgDurationMs", durCnt == 0 ? 0 : durSum / durCnt);
        out.put("maxDurationMs", durMax);
        List<Path> segs = existingSegments();
        out.put("segments", segs.size());
        if (!segs.isEmpty())
            out.put("currentSegment", segs.get(segs.size() - 1).toString());
        return out;
    }

    /** Deletes segments outside the count/age window. Oldest are removed first. */
    void prune() {
        synchronized (lock()) {
        List<Path> segs = existingSegments();
        long now = System.currentTimeMillis();
        int removable = segs.size();
        for (int i = 0; i < segs.size(); i++) {
            Path seg = segs.get(i);
            boolean overCount = (segs.size() - i) > maxSegments;
            boolean tooOld = ageMillis(seg, now) > maxAgeMillis;
            if ((overCount || tooOld) && removable > 1) {
                try {
                    Files.deleteIfExists(seg);
                    removable--;
                } catch (IOException ignored) {
                    // best-effort: retried on the next append
                }
            }
        }
        }
    }

    private long ageMillis(Path seg, long now) {
        try {
            return now - Files.getLastModifiedTime(seg).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    /** Existing segments, ascending by numeric suffix. */
    private List<Path> existingSegments() {
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(dir))
            return out;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, PREFIX + "*" + SUFFIX)) {
            for (Path p : ds)
                if (segmentNumber(p) > 0)
                    out.add(p);
        } catch (IOException e) {
            return out;
        }
        out.sort(Comparator.comparingInt(this::segmentNumber));
        return out;
    }

    private int segmentNumber(Path p) {
        String name = p.getFileName().toString();
        if (!name.startsWith(PREFIX) || !name.endsWith(SUFFIX))
            return -1;
        try {
            return Integer.parseInt(name.substring(PREFIX.length(), name.length() - SUFFIX.length()));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String line) {
        if (line == null || line.isBlank())
            return null;
        try {
            Object parsed = JsonIn.silentParse(line);
            if (parsed instanceof Map<?, ?> m)
                return (Map<String, Object>) m;
        } catch (RuntimeException ignored) {
            // a torn/partial line is skipped
        }
        return null;
    }

    private static String asString(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
