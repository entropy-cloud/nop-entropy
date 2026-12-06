package io.nop.ib.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * IB-FIX-6 guard (2026-12-06): a RUNNING job that stops producing output must be declared
 * dead, or it holds its lane slot forever.
 *
 * <p>Why this exists: {@code catch (Throwable)} (IB-FIX-1) only covers a lane thread that
 * dies by <em>throwing</em>. Observed live the same day, a {@code test} job sat at
 * {@code stage=compile} for 1,398 s while {@code ps} showed zero Maven/surefire processes —
 * nothing threw, {@code finally} never ran, and every later submit queued behind the corpse.
 *
 * <p>The liveness signal is the job's own output (the {@code LineTee} refreshes
 * {@code lastActivityNanos} on every byte), not the process table: a legitimately long
 * Maven build writes its log continuously even when its children have arbitrary names.
 */
class TestJobStallWatchdog {

    /** Pin 1: a RUNNING job silent past the timeout is failed and reports why. */
    @Test
    void silentRunningJobIsDeclaredStalled() throws Exception {
        Path root = fixtureProject();
        ServiceCore core = new ServiceCore(4, new ProjectQueue(), System::currentTimeMillis);
        JobRegistry registry = core.registry();
        BuildJob job = registry.create(root.toString(), "test", root, List.of(), false);

        synchronized (job) {
            job.state = BuildJob.State.RUNNING;
            job.startedAt = System.currentTimeMillis();
            // pretend the last sign of life was one second beyond the timeout
            job.lastActivityNanos =
                    System.nanoTime()
                            - TimeUnit.MILLISECONDS.toNanos(
                                    ServiceCore.DEFAULT_JOB_STALL_TIMEOUT_MILLIS + 1000);
        }

        assertEquals(1, core.reapStalledJobs(), "a silent RUNNING job is reclaimed");

        assertTrue(job.isTerminal(), "state must be terminal, not RUNNING: " + job.state);
        assertEquals(BuildJob.State.FAILED, job.state);
        assertNotNull(job.error, "the reclaim must explain itself");
        assertTrue(job.error.contains("stalled"), "error names the cause: " + job.error);
        assertTrue(job.error.contains(job.id), "error points at the job's own log: " + job.error);
        assertEquals(
                io.nop.ib.runtime.IbRuntimeConstants.EXIT_MAVEN_TIMEOUT,
                job.exit,
                "exit code distinguishes a stall from an ordinary build failure");
        assertTrue(job.finishedAt > 0, "finishedAt is stamped so retention/pruning works");
    }

    /** Pin 2: recent activity keeps a job alive — the watchdog must not kill a live build. */
    @Test
    void activeRunningJobIsNeverReclaimed() throws Exception {
        Path root = fixtureProject();
        ServiceCore core = new ServiceCore(4, new ProjectQueue(), System::currentTimeMillis);
        JobRegistry registry = core.registry();
        BuildJob job = registry.create(root.toString(), "test", root, List.of(), false);

        synchronized (job) {
            job.state = BuildJob.State.RUNNING;
            job.startedAt = System.currentTimeMillis();
            job.lastActivityNanos = System.nanoTime(); // just wrote output
        }

        assertEquals(0, core.reapStalledJobs(), "a job that just wrote is alive");
        assertFalse(job.isTerminal(), "still running: " + job.state);
    }

    /** Pin 3: QUEUED and already-terminal jobs are out of scope — a queued job has no lane. */
    @Test
    void queuedAndTerminalJobsAreLeftAlone() throws Exception {
        Path root = fixtureProject();
        ServiceCore core = new ServiceCore(4, new ProjectQueue(), System::currentTimeMillis);
        JobRegistry registry = core.registry();

        BuildJob queued = registry.create(root.toString(), "test", root, List.of(), false);
        BuildJob done = registry.create(root.toString(), "check", root, List.of(), false);
        long longAgo =
                System.nanoTime()
                        - TimeUnit.MILLISECONDS.toNanos(
                                ServiceCore.DEFAULT_JOB_STALL_TIMEOUT_MILLIS * 10);
        synchronized (queued) {
            queued.lastActivityNanos = longAgo;
        }
        synchronized (done) {
            done.state = BuildJob.State.DONE;
            done.exit = 0;
            done.finishedAt = System.currentTimeMillis();
            done.lastActivityNanos = longAgo;
        }

        assertEquals(0, core.reapStalledJobs(), "neither a queued nor a finished job is 'stalled'");
        assertEquals(BuildJob.State.QUEUED, queued.state, "a queued job must not be failed");
        assertEquals(BuildJob.State.DONE, done.state, "a terminal job keeps its verdict");
    }

    /** Pin 4: a freshly-started job with no output yet falls back to its start time. */
    @Test
    void jobWithNoOutputYetIsJudgedByStartTime() throws Exception {
        Path root = fixtureProject();
        ServiceCore core = new ServiceCore(4, new ProjectQueue(), System::currentTimeMillis);
        JobRegistry registry = core.registry();
        BuildJob job = registry.create(root.toString(), "test", root, List.of(), false);

        synchronized (job) {
            job.state = BuildJob.State.RUNNING;
            // started long ago, never wrote a byte — this is exactly the observed hang
            job.startedAt =
                    System.currentTimeMillis()
                            - ServiceCore.DEFAULT_JOB_STALL_TIMEOUT_MILLIS
                            - 5000;
            job.lastActivityNanos = 0L;
        }

        assertEquals(1, core.reapStalledJobs(),
                "a job that never produced output is judged by when it started");
        assertTrue(job.isTerminal(), "and it is reclaimed: " + job.state);
    }

    private Path fixtureProject() throws Exception {
        Path repo = Files.createTempDirectory("ib-stall");
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        return repo;
    }
}
