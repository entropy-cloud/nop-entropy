package io.nop.ib.cli;

import io.nop.ib.json.JsonOut;
import io.nop.ib.util.AtomicFiles;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Durable run record (mvn-output equivalence for an AI-driven workflow): every
 * {@code ib compile/test/check} mirrors its human output into
 * {@code _tmp/nop-ib/<cmd>-<timestamp>.log} (the repo's unified temp directory,
 * per AGENTS.md) and writes the machine-readable {@code .nop-ib/last-run.json}
 * on close (state, not temp — it lives with the other .nop-ib state files).
 * mvn's consumers are a terminal and surefire-reports; nop-ib's consumers are
 * AI sessions and post-hoc audits, which must be able to read the full
 * evidence (failure details, stderr tails, slow classes, pollution events,
 * compiler diagnostics) after the process is gone.
 *
 * <p>Thread-safe: module reports arrive concurrently from the -pl pool.
 */
public final class RunLog implements AutoCloseable {
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final Path repoRoot;
    private final Path logFile;
    private final Path stateFile;
    private final String cmd;
    private final LocalDateTime startedAt = LocalDateTime.now();
    private final long startNanos = System.nanoTime();
    private final List<Map<String, Object>> moduleEntries = new ArrayList<>();
    private final List<String> generalLines = new ArrayList<>();
    private int exitCode;
    /** set by compile/test/check when plan.requiresMavenFallback() held */
    private String runFallbackReason;
    /** final verdict; captured by getLastVerdict() before close for telemetry */
    private Map<String, Object> verdict;
    private boolean closed;
    /** true when the log file could not be created: all writes become no-ops */
    private final boolean disabled;

    private RunLog(Path repoRoot, String cmd, boolean disabled) {
        this.repoRoot = repoRoot;
        this.cmd = cmd;
        this.disabled = disabled;
        // run logs are temp evidence: the repo's unified _tmp/ directory (AGENTS.md)
        this.logFile = repoRoot.resolve("_tmp").resolve("nop-ib")
                .resolve(cmd + "-" + startedAt.format(TS) + ".log");
        // last-run.json is STATE (like .nop-ib/last-failed.json), not temp
        this.stateFile = repoRoot.resolve(".nop-ib").resolve("last-run.json");
    }

    public static RunLog start(Path repoRoot, String cmd) {
        RunLog log = new RunLog(repoRoot, cmd, false);
        try {
            Files.createDirectories(log.logFile.getParent());
            Files.writeString(log.logFile,
                    "# nop-ib " + cmd + " log " + log.startedAt + System.lineSeparator(),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            // log persistence is best-effort telemetry; the run verdict must not
            // depend on it. A disabled log simply leaves nothing to read.
            return new RunLog(repoRoot, cmd, true);
        }
        return log;
    }

    /** a line that belongs to the run as a whole (usage errors, fallbacks...). */
    public synchronized void line(String line) {
        if (disabled)
            return;
        generalLines.add(line);
        append(line);
    }

    /** one module's outcome: the same human line the console shows, plus the
     *  structured entry that will land in last-run.json. */
    public synchronized void module(Map<String, Object> report, String humanLine) {
        Object detail = report.get("failedDetail");
        module(report, humanLine, detail instanceof String s ? s : null);
    }

    /**
     * Overload accepting the full, untruncated failure detail so the on-disk run
     * log preserves complete diagnostics even when the inline JSON report bounds
     * {@code failedDetail} (plan 2601 G4d).
     */
    public synchronized void module(Map<String, Object> report, String humanLine, String fullFailedDetail) {
        if (disabled)
            return;
        moduleEntries.add(new LinkedHashMap<>(report));
        append(humanLine);
        if (fullFailedDetail != null && !fullFailedDetail.isBlank()) {
            for (String l : fullFailedDetail.split("\n"))
                append("    " + l);
        }
    }

    public synchronized void exitCode(int code) {
        this.exitCode = code;
    }

    /**
     * Records that the run as a whole lost the fast path and delegated to Maven
     * ({@code plan.requiresMavenFallback()}). Drives the telemetry {@code outcome}
     * ({@code fallback} vs {@code fast-path}) and carries the reason, so the
     * efficiency audit can tell "ib did it" from "Maven did it".
     */
    public synchronized void fallback(String reason) {
        if (reason != null && !reason.isBlank() && runFallbackReason == null)
            runFallbackReason = reason;
    }

    private void append(String line) {
        try {
            Files.writeString(logFile, line + System.lineSeparator(),
                    StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // best-effort: see start()
        }
    }

    /** writes last-run.json and captures the telemetry verdict; prints nothing. */
    @Override
    public synchronized void close() {
        if (closed)
            return;
        closed = true;
        if (disabled)
            return;
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("cmd", cmd);
        doc.put("log", logFile.toString());
        doc.put("startedAt", startedAt.toString());
        doc.put("exitCode", exitCode);
        doc.put("modules", moduleEntries);
        if (!generalLines.isEmpty())
            doc.put("notes", generalLines);
        try {
            AtomicFiles.writeString(stateFile, JsonOut.write(doc));
        } catch (IOException ignored) {
            // best-effort: see start()
        }
        this.verdict = buildVerdict();
    }

    /**
     * The telemetry record for this run (see {@link io.nop.ib.service.RunTelemetry}
     * for the schema rationale). Built lazily; null before {@link #close()}.
     */
    public synchronized Map<String, Object> getTelemetryVerdict() {
        return verdict;
    }

    /**
     * Builds the one-record-per-run telemetry summary. Keys are the audit schema:
     * which project, which cmd/args, how long, did it fail, did it reach Maven,
     * and the retained evidence path. Callers (the CLI commands) merge in the
     * {@code args} list so the record is self-describing without a second pass.
     */
    Map<String, Object> buildVerdict() {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("projectDir", repoRoot.toString());
        v.put("cmd", cmd);
        v.put("startedAt", startedAt.format(ISO));
        v.put("durationMs", Duration.ofNanos(System.nanoTime() - startNanos).toMillis());
        v.put("exitCode", exitCode);
        v.put("ok", exitCode == 0);
        v.put("source", "cli");
        Map<String, Object> impact = ExecImpact.summarize(moduleEntries, runFallbackReason != null);
        v.put("outcome", impact.get("outcome"));
        if (runFallbackReason != null)
            v.put("fallbackReason", runFallbackReason);
        v.put("modulesFast", impact.get("modulesFast"));
        v.put("modulesDelegated", impact.get("modulesDelegated"));
        v.put("modulesNoWork", impact.get("modulesNoWork"));
        v.put("modulesTotal", moduleEntries.size());
        int failedModules = 0;
        for (Map<String, Object> m : moduleEntries)
            if (Boolean.FALSE.equals(m.get("ok")))
                failedModules++;
        v.put("failedModules", failedModules);
        v.put("logPath", logFile.toString());
        return v;
    }

    /** The run as a whole delegated to Maven (plan fallback or mvn passthrough). */
    boolean hasRunFallback() {
        return runFallbackReason != null;
    }

    public Path getLogFile() {
        return logFile;
    }

    static void announce(PrintWriter out, RunLog log) {
        if (log != null && !log.disabled)
            out.println("[nop-ib] log: " + log.getLogFile());
    }
}
