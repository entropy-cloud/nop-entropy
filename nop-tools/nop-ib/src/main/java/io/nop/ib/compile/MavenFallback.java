package io.nop.ib.compile;

import io.nop.ib.NopIbException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Cold-path delegation: runs real Maven for routes the fast path cannot own
 * (AOP/codegen modules, stale model). Wave 11: mvnq is no longer invoked —
 * ib owns concurrency in-process. Maven location: system property
 * {@code nop.ib.maven} > project mvnw > mvn from PATH.
 */
public final class MavenFallback {
    public static final int EXIT_MAVEN_TIMEOUT = 75;
    /** @deprecated Use {@link #EXIT_MAVEN_TIMEOUT}. */
    @Deprecated
    public static final int EXIT_LOCK_TIMEOUT = EXIT_MAVEN_TIMEOUT;

    private final Path repoRoot;
    private final Duration timeout;

    /**
     * plan 2583: in-process concurrency gate for ALL Maven delegations of this
     * JVM (service process included). Default serial: the parallel `-pl` module
     * sweep used to derive one concurrent `mvn -am` process per module against
     * the same worktree (write race). Override with nop.ib.mavenConcurrency.
     */
    private static final java.util.concurrent.Semaphore MAVEN_GATE =
            new java.util.concurrent.Semaphore(
                    Math.max(1, Integer.getInteger("nop.ib.mavenConcurrency", 1)));

    /** test seam: how many delegation permits are currently held. */
    static int gateAvailablePermits() {
        return MAVEN_GATE.availablePermits();
    }

    /** IB-FIX-8 pin seam: drain every gate permit; @return how many were taken. */
    static int gateDrainForTest() throws InterruptedException {
        int taken = 0;
        while (MAVEN_GATE.tryAcquire(50, TimeUnit.MILLISECONDS))
            taken++;
        return taken;
    }

    /** IB-FIX-8 pin seam: give back permits taken by {@link #gateDrainForTest()}. */
    static void gateReleaseForTest(int n) {
        MAVEN_GATE.release(n);
    }

    public Duration getTimeout() {
        return timeout;
    }

    public MavenFallback(Path repoRoot) {
        // 2026-11-20 governance: 60min default let a lock-starved delegation hold a
        // service lane unobservably for an hour (nop-rg-vector E2E observation).
        // 10min default, overridable via nop.ib.maven.timeout (minutes).
        // plan 2609 W2: sysprop read centralized in IbTimeouts.
        this(repoRoot, io.nop.ib.runtime.IbTimeouts.mavenDelegationTimeout());
    }

    public MavenFallback(Path repoRoot, Duration timeout) {
        this.repoRoot = repoRoot;
        this.timeout = timeout;
    }

    /**
     * wave 11 item 2: list form used by the {@code mvn} passthrough. Args are
     * whitespace-joined into the same delegate path — fine for goals, flags
     * and {@code -pl :module}; values containing spaces are not a mvn CLI case.
     */
    public int delegate(List<String> mavenArgs, Appendable out, Appendable err) {
        return delegate(String.join(" ", mavenArgs), out, err);
    }

    /**
     * IB-FIX-8 (2026-12-06): bounded, interruptible acquisition of the in-process
     * Maven gate. The old {@code MAVEN_GATE.acquire()} was an UNBOUNDED block on
     * the service lane thread: if a permit ever leaked or was held by a wedged
     * delegation, the waiting job sat silent forever with zero child processes and
     * no log writes — exactly the 1,398-second zombie of 2026-12-06 (job stuck at
     * {@code stage=compile}, {@code ps} showing no Maven/surefire processes,
     * nothing thrown, {@code catch (Throwable)} never firing). A semaphore wait
     * also swallows no interrupt but never wakes on one unless thrown, so the
     * IB-FIX-6 log-liveness watchdog was the only backstop — a mitigation, not a
     * bound.
     *
     * <p>Now the wait is bounded ({@code nop.ib.mavenGateTimeoutMillis}, default
     * delegation timeout + 60s slack), polls in 500ms slices so an interrupt is
     * honored promptly, publishes a {@code maven-gate-wait} progress phase so the
     * wait is visible over GET /v1/job/{id}, and fails LOUDLY (NopIbException)
     * on starvation — the lane is freed and the cause is in the job's error
     * field, never a silent corpse.
     */
    private void acquireGate(String mavenArgs, Appendable err)
            throws IOException, InterruptedException {
        long gateTimeoutMs = io.nop.ib.runtime.IbTimeouts.mavenGateTimeoutMillis(timeout);
        long deadlineNanos = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(Math.max(1_000L, gateTimeoutMs));
        long lastProgress = 0L;
        while (!MAVEN_GATE.tryAcquire(500, TimeUnit.MILLISECONDS)) {
            if (Thread.currentThread().isInterrupted())
                throw new InterruptedException("interrupted while waiting for the maven gate");
            long now = System.nanoTime();
            if (now - lastProgress >= TimeUnit.SECONDS.toNanos(10)) {
                lastProgress = now;
                io.nop.ib.runtime.ProgressRegistry.update(repoRoot, java.util.Map.of(
                        "phase", "maven-gate-wait",
                        "cmd", mavenArgs.length() > 120
                                ? mavenArgs.substring(0, 120) + "..." : mavenArgs));
                err.append("waiting for maven gate (free permits: ")
                        .append(String.valueOf(gateAvailablePermits()))
                        .append(")\n");
            }
            if (now - deadlineNanos >= 0) {
                throw new NopIbException(
                        "maven delegation gate starved: no permit within " + gateTimeoutMs
                                + "ms for: " + mavenArgs
                                + " (nop.ib.mavenGateTimeoutMillis; a prior delegation"
                                + " never released its permit — IB-FIX-8 fail-loud)");
            }
        }
    }

    public int delegate(String mavenArgs, Appendable out, Appendable err) {
        // wave 11 owner adjudication: the mvnq wrapper (and its build.lock) is
        // no longer invoked — ib controls concurrency in-process (design 07 §三).
        // plan 2583: all in-process Maven delegations share one gate (default
        // serial) so the parallel `-pl` test sweep cannot derive several
        // concurrent `mvn -am` builds against the same worktree.
        Path mvnw = repoRoot.resolve("mvnw");
        List<String> cmd = new ArrayList<>();
        String configured = System.getProperty("nop.ib.maven");
        if (configured != null && !configured.isBlank()) {
            cmd.add(configured);
        } else if (Files.isRegularFile(mvnw)) {
            // external project with its own wrapper
            cmd.add("bash");
            cmd.add(mvnw.toAbsolutePath().toString());
        } else {
            // external project without a wrapper (flink-agents observation,
            // defect 24): the old code invoked repoRoot/mvnw regardless and the
            // delegation degraded to a bash "No such file or directory" line with
            // zero test summaries. Plain mvn from PATH honors the same project pom.
            cmd.add("mvn");
        }
        for (String arg : mavenArgs.split("\\s+"))
            if (!arg.isBlank())
                cmd.add(arg);
        boolean gateAcquired = false;
        Process process = null;
        try {
            acquireGate(mavenArgs, err);
            gateAcquired = true;
            // progress surface: a multi-minute delegation that reports nothing is
            // indistinguishable from a hang over GET /v1/job/{id} — publish the
            // phase (best-effort; plain-CLI runs without the service layer skip it)
            io.nop.ib.runtime.ProgressRegistry.update(repoRoot, java.util.Map.of(
                    "phase", "maven-delegate",
                    "cmd", mavenArgs.length() > 120
                            ? mavenArgs.substring(0, 120) + "..." : mavenArgs));
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(repoRoot.toFile());
            pb.redirectErrorStream(true);
            process = io.nop.ib.runtime.ChildProc.startWithEofStdin(pb);
            final Process proc = process;
            // plan 2588: registered while alive so a running-cancel can tree-
            // kill the delegation (mvn forks its own children)
            io.nop.ib.runtime.ProcessTracker.register(repoRoot, proc);
            try {
                // plan 2583: output is pumped by a daemon thread so a chatty or
                // hung Maven can never block the reader and defeat waitFor's
                // timeout. waitFor is the authority.
                Thread pump = new Thread(() -> {
                    try (var reader = new java.io.InputStreamReader(proc.getInputStream(),
                            java.nio.charset.StandardCharsets.UTF_8)) {
                        io.nop.ib.util.BoundedLines lines =
                                io.nop.ib.util.BoundedLines.truncating(reader, 64 * 1024);
                        String line;
                        while ((line = lines.readLine()) != null) {
                            out.append(line).append('\n');
                        }
                    } catch (IOException ignored) {
                        // stream torn down with the process (timeout/cancel destroy)
                    }
                }, "nop-ib-maven-pump");
                pump.setDaemon(true);
                pump.start();
                boolean finished = proc.waitFor(timeout.toSeconds(), TimeUnit.SECONDS);
                if (!finished) {
                    io.nop.ib.runtime.ProcessTracker.killProcessTree(proc);
                    // bounded join: never leak the pump thread, never hang here
                    pump.join(5_000L);
                    err.append("maven delegation timed out after ")
                            .append(String.valueOf(timeout.toSeconds())).append("s: ")
                            .append(mavenArgs).append('\n');
                    return EXIT_LOCK_TIMEOUT;
                }
                pump.join(5_000L);
                return proc.exitValue();
            } finally {
                io.nop.ib.runtime.ProcessTracker.unregister(repoRoot, proc);
            }
        } catch (IOException e) {
            throw new NopIbException("failed to launch maven delegation: " + mavenArgs, e);
        } catch (InterruptedException e) {
            if (process != null)
                io.nop.ib.runtime.ProcessTracker.killProcessTree(process);
            Thread.currentThread().interrupt();
            throw new NopIbException("interrupted during maven delegation", e);
        } finally {
            if (gateAcquired)
                MAVEN_GATE.release();
        }
    }

    /** -pl form that stays below package phases (design 01 §15.1: 回退分档). */
    public int compileModules(List<String> modules, Appendable out, Appendable err) {
        return delegate("-pl " + plSelectors(modules)
                + " -am compile test-compile -q", out, err);
    }

    /** -pl 选择器：artifactId 须带 ':' 前缀（Maven reactor 选择器 :artifactId）——裸名会被
     *  解析为相对路径项目而报 "requested required projects ... do not exist"
     *  （2026-11-20 nop-rg-vector 回退实测暴露；depsUnresolved 路径同样受益） */
    public static String plSelectors(List<String> modules) {
        return modules.stream()
                .map(m -> m.startsWith(":") ? m : ":" + m)
                .reduce((a, b) -> a + "," + b).orElse("");
    }
}
