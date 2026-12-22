package io.nop.ib.service;
  
import io.nop.ib.model.IbModel;
import io.nop.ib.runtime.ProcessTracker;

import io.nop.ib.runtime.ProgressRegistry;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2588 pins: idempotent submit (clientRequestId), long-poll intermediate
 * state (phase/queueAhead/waitedMs), the durable per-job log tee with stream
 * markers, progress publication, log cleanup at prune time and the RUNNING
 * cancel path (process-tree kill + CANCELLED with exit=-1 + log record).
 */
@org.junit.jupiter.api.Timeout(value = 30, unit = java.util.concurrent.TimeUnit.SECONDS)
class TestAsyncJobApi {

    @org.junit.jupiter.api.AfterEach
    void cleanProgress() {
        ProgressRegistry.clear(Path.of("/fake/progress"));
        ProgressRegistry.clear(Path.of("/fake/cancel-wake"));
    }

    /** DF-13b (TEST-13): exceeding RETAINED=100 terminal jobs evicts the oldest job and deletes its log file. */
    @Test
    void pruneEvictsJobsBeyondRetainedCapAndDeletesLogFile() throws Exception {
        Path repo = fixtureProject();
        ServiceCore core = new ServiceCore(2, (args, engine, root, out, err, budget) -> 0);
        JobRegistry reg = core.registry();
        List<BuildJob> created = new java.util.ArrayList<>();
        for (int i = 0; i < JobRegistry.RETAINED + 5; i++) {
            BuildJob j = reg.create(repo.toString(), "status", repo.toRealPath(), List.of(), false, "cap-" + i);
            j.logFile = ServiceCore.jobLogFile(repo.toRealPath(), j.id);
            Files.createDirectories(j.logFile.getParent());
            Files.writeString(j.logFile, "log-" + i + "\n");
            j.state = BuildJob.State.DONE;
            j.exit = 0;
            j.finishedAt = 1000L + i;
            reg.recordTerminal(j);
            created.add(j);
        }
        reg.prune();
        BuildJob oldest = created.get(0);
        BuildJob newest = created.get(created.size() - 1);
        assertNull(reg.get(oldest.id), "oldest job beyond RETAINED cap must be evicted");
        assertFalse(Files.exists(oldest.logFile), "evicted job log file must be deleted");
        assertNotNull(reg.get(newest.id), "newest job within RETAINED cap stays queryable");
        assertTrue(Files.exists(newest.logFile), "retained job log file stays on disk");
    }


    private Path fixtureProject() throws Exception {
        Path repo = Files.createTempDirectory("ib-async");
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Map<String, Object> model = new java.util.LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", new java.util.LinkedHashMap<>());
        model.put("modules", List.of());
        Files.writeString(repo.resolve(".nop-ib/model.json"),
                io.nop.ib.json.JsonOut.write(model));
        Process p = new ProcessBuilder("git", "init", "-q").directory(repo.toFile()).start();
        p.waitFor();
        new ProcessBuilder("git", "config", "user.email", "t@t").directory(repo.toFile()).start().waitFor();
        new ProcessBuilder("git", "config", "user.name", "t").directory(repo.toFile()).start().waitFor();
        new ProcessBuilder("git", "add", "-A").directory(repo.toFile()).start().waitFor();
        new ProcessBuilder("git", "commit", "-qm", "init").directory(repo.toFile()).start().waitFor();
        return repo;
    }

    /** idempotent submit: same (root, clientRequestId) returns the SAME job, no second enqueue. */
    @Test
    void idempotentSubmitDeduplicates() throws Exception {
        Path repo = fixtureProject();
        ServiceCore core = new ServiceCore(4, io.nop.ib.NopIbMain::run);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        core.cli = (args, engine, root, out, err, budget) -> {
            started.countDown();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return 0;
        };
        BuildJob first = core.submit(repo.toString(), "status", List.of(), false, "retry-1");
        assertTrue(started.await(30, TimeUnit.SECONDS), "job starts");
        BuildJob replay = core.submit(repo.toString(), "status", List.of(), false, "retry-1");
        assertEquals(first.id, replay.id, "same clientRequestId returns the existing job id");
        assertTrue(replay.replayed, "replay response is flagged");
        assertEquals(1, core.registry().ofRoot(repo.toRealPath()).size(),
                "no second job was enqueued for the same idempotency key");
        // a different key or root creates a normal (new) job
        BuildJob other = core.submit(repo.toString(), "status", List.of(), false, "retry-2");
        assertTrue(other.replayed == false, "fresh key is not a replay");
        release.countDown();
        core.await(first);
    }

    /**
     * in-flight coalescing (2026-11-22 multi-agent audit): a submission whose
     * (root, cmd, args) matches a QUEUED (not yet started) job coalesces onto
     * it — result-equivalent because the queued job executes against the
     * latest source. A RUNNING job never absorbs submissions (its input set is
     * already snapshotted): the identical command re-enqueues and, when nothing
     * changed, hits the test cache on the fast path. Terminal jobs likewise do
     * not absorb.
     */
    @Test
    void identicalQueuedSubmissionCoalescesButRunningDoesNot() throws Exception {
        Path repo = fixtureProject();
        ServiceCore core = new ServiceCore(4, io.nop.ib.NopIbMain::run);
        java.util.concurrent.atomic.AtomicInteger invocations = new java.util.concurrent.atomic.AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch park = new CountDownLatch(1);
        core.cli = (args, engine, root, out, err, budget) -> {
            invocations.incrementAndGet();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return 0;
        };

        // hold the lane with a parked head so the first identical pair stays QUEUED
        core.cli = (args, engine, root, out, err, budget) -> {
            try {
                park.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return 0;
        };
        BuildJob head = core.submit(repo.toString(), "status", List.of(), false, "agent-0");
        for (int i = 0; i < 200 && head.startedAt == 0; i++)
            Thread.sleep(10);

        // restore the counting cli for the queued jobs
        core.cli = (args, engine, root, out, err, budget) -> {
            invocations.incrementAndGet();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return 0;
        };

        // scenario 1: identical B coalesces onto QUEUED A; different args enqueue separately
        BuildJob a = core.submit(repo.toString(), "test", List.of("-pl", ":app"), false, "agent-1");
        BuildJob b = core.submit(repo.toString(), "test", List.of("-pl", ":app"), false, "agent-2");
        assertEquals(a.id, b.id, "identical submission coalesces onto the QUEUED job");
        assertTrue(b.coalesced, "coalesced submission is flagged");
        BuildJob c = core.submit(repo.toString(), "test", List.of("-pl", ":lib"), false, "agent-3");
        assertFalse(c.id.equals(a.id), "different args enqueue separately");
        release.countDown();
        park.countDown();
        core.await(a);
        core.await(c);
        core.await(head);
        assertEquals(2, invocations.get(), "coalesced pair built once, distinct job built once");

        // scenario 2: A RUNNING (inputs already snapshotted) must NOT absorb B
        CountDownLatch release2 = new CountDownLatch(1);
        core.cli = (args, engine, root, out, err, budget) -> {
            try {
                release2.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return 0;
        };
        BuildJob run = core.submit(repo.toString(), "test", List.of("-pl", ":app"), false, "agent-4");
        for (int i = 0; i < 200 && run.startedAt == 0; i++)
            Thread.sleep(10); // lane worker sets RUNNING asynchronously
        assertTrue(run.startedAt > 0, "job runs immediately (lane idle)");
        BuildJob b2 = core.submit(repo.toString(), "test", List.of("-pl", ":app"), false, "agent-5");
        assertFalse(b2.id.equals(run.id), "RUNNING job never absorbs identical submissions");
        assertFalse(b2.coalesced);
        release2.countDown();
        core.await(run);
        core.await(b2);

        // scenario 3: terminal job does not absorb new submissions
        BuildJob again = core.submit(repo.toString(), "test", List.of("-pl", ":app"), false, "agent-6");
        assertFalse(again.id.equals(run.id), "terminal job does not absorb new submissions");
        core.await(again);
    }

    /** long-poll: a queued job answers the explicit intermediate state after waitMs. */
    @Test
    void longPollReturnsQueuedIntermediateState() throws Exception {
        Path root = Path.of("/fake/longpoll");
        ProjectQueue lane = new ProjectQueue();
        ServiceCore core = new ServiceCore(4, lane, io.nop.ib.NopIbMain::run);
        JobRegistry registry = core.registry();
        CountDownLatch gate = new CountDownLatch(1);
        BuildJob head = registry.create("p", "status", root, List.of(), false);
        assertTrue(lane.submit(head, () -> {
            // mimic ServiceCore.execute: the lane wrapper only sets runningCmd,
            // the RUNNING transition happens inside the execution body
            head.state = BuildJob.State.RUNNING;
            try {
                gate.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        BuildJob queued = registry.create("p", "test", root, List.of(), true);
        assertTrue(lane.submit(queued, () -> { }));
        BuildJob queued2 = registry.create("p", "test", root, List.of(), true);
        assertTrue(lane.submit(queued2, () -> { }));
        // the head must be RUNNING (not still QUEUED) when we snapshot the tail
        for (int i = 0; i < 200 && lane.runningCmd(root) == null; i++)
            Thread.sleep(10);
        assertEquals("status", lane.runningCmd(root), "head job started");

        long t0 = System.currentTimeMillis();
        core.waitForChange(queued2, 800);
        long waited = System.currentTimeMillis() - t0;
        assertTrue(waited >= 700, "waitMs is honored, waited " + waited + "ms");
        Map<String, Object> snap = core.pendingSnapshot(queued2, waited);
        assertEquals(queued2.id, snap.get("id"));
        assertEquals("queued", snap.get("state"));
        assertEquals("queued", snap.get("phase"), "explicit queued phase, never a reused failed");
        assertEquals(1, ((Number) snap.get("queueAhead")).intValue(),
                "the queued job ahead counts as queueAhead (the RUNNING head does not)");
        assertTrue(((Number) snap.get("waitedMs")).longValue() >= 700);
        gate.countDown();
    }

    /**
     * progress published by the CLI thread is visible ONLY to the running job's
     * snapshot: ProgressRegistry is keyed by repoRoot (lane-wide), so a queued
     * job surfacing it would read as "my build is already executing" — the
     * 2026-11-22 live-audit misjudgment. Queued snapshots carry queueWaitMs and
     * the lane context (queueAheadIds/runningJobId) instead.
     */
    @Test
    void progressVisibleOnlyToRunningJob() throws Exception {
        Path root = Path.of("/fake/progress");
        ProjectQueue lane = new ProjectQueue();
        ServiceCore core = new ServiceCore(4, lane, io.nop.ib.NopIbMain::run);
        JobRegistry registry = core.registry();
        CountDownLatch gate = new CountDownLatch(1);
        BuildJob head = registry.create("p", "status", root, List.of(), false);
        assertTrue(lane.submit(head, () -> {
            try {
                gate.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        BuildJob job = registry.create("p", "test", root, List.of(), true);
        assertTrue(lane.submit(job, () -> { }));
        // mirror the production execute() transition (ServiceCore.execute is the
        // QUEUED→RUNNING point; the test bypasses it via a raw lane runnable)
        head.state = BuildJob.State.RUNNING;
        head.startedAt = System.currentTimeMillis();
        // the CLI thread (TestCommand/CompileCommand) publishes under the ROOT key
        ProgressRegistry.update(root, Map.of("stage", "test", "modulesTotal", 7, "modulesDone", 3));

        Map<String, Object> queuedSnap = core.pendingSnapshot(job, 0);
        assertEquals("queued", queuedSnap.get("phase"));
        assertNull(queuedSnap.get("progress"), "queued job must not see lane-wide progress");
        assertNull(queuedSnap.get("logTail"), "queued job must not see another job's log tail");
        assertNotNull(queuedSnap.get("queueWaitMs"), "queued wait time is explicit");
        assertEquals("test", queuedSnap.get("cmd"));
        assertEquals(head.id, queuedSnap.get("runningJobId"), "lane head is identified");

        Map<String, Object> runningSnap = core.pendingSnapshot(head, 0);
        assertEquals("running", runningSnap.get("phase"));
        assertNotNull(runningSnap.get("progress"), "running job sees its own progress");
        assertEquals(7, ((Number) ((Map<?, ?>) runningSnap.get("progress")).get("modulesTotal")).intValue());
        gate.countDown();
    }

    /** job log: stdout/stderr tee with markers, logPath in the snapshot; prune keeps the
     * newest {@link JobHistory#RETAINED} terminal jobs in memory (durable history in
     * history.jsonl covers the rest — TestJobHistory). Only jobs beyond the retention
     * cap are forgotten together with their log files. */
    @Test
    void jobLogTeeMarkersAndPruneCleanup() throws Exception {
        Path repo = fixtureProject();
        ServiceCore core = new ServiceCore(4, io.nop.ib.NopIbMain::run);
        core.cli = (args, engine, root, out, err, budget) -> {
            out.println("[nop-ib] hello stdout marker");
            err.println("hello stderr marker");
            return 0;
        };
        BuildJob job = core.submit(repo.toString(), "status", List.of(), true);
        core.await(job);
        assertNotNull(job.logFile, "the job carries its log path");
        assertEquals(ServiceCore.jobLogFile(repo.toRealPath(), job.id), job.logFile);
        String log = Files.readString(job.logFile);
        assertTrue(log.contains("[out] [nop-ib] hello stdout marker"),
                "stdout is tee'd with the [out] marker, got: " + log);
        assertTrue(log.contains("[err] hello stderr marker"),
                "stderr is tee'd with the [err] marker");
        Map<String, Object> snap = job.snapshot();
        assertEquals(job.logFile.toString(), snap.get("logPath"), "logPath is in the snapshot");

        // within the retention cap the terminal job stays queryable regardless of age
        job.finishedAt = System.currentTimeMillis() - 11 * 60_000L;
        core.registry().prune();
        assertNotNull(core.job(job.id), "recent-100 terminal jobs are retained in memory");
        assertTrue(Files.exists(job.logFile), "retained job keeps its log file");
        // the terminal summary is recorded in the in-memory history either way
        assertEquals(1, core.registry().terminalHistory().size());
        assertEquals(job.id, core.registry().terminalHistory().get(0).get("id"));
    }

    /**
     * RUNNING cancel: the registered child process tree dies (grand-children
     * included — Java destroyForcibly alone only kills the direct child), the
     * job reaches CANCELLED with exit=-1 and the log records the cancel point.
     */
    @Test
    void cancelRunningKillsProcessTree() throws Exception {
        Path repo = fixtureProject();
        ServiceCore core = new ServiceCore(4, io.nop.ib.NopIbMain::run);
        AtomicReference<Process> child = new AtomicReference<>();
        CountDownLatch registered = new CountDownLatch(1);
        core.cli = (args, engine, root, out, err, budget) -> {
            // bash keeps a grand-child (sleep) alive: the tree-kill must reach it.
            // The sleep pid goes to a file — once bash dies the sleep is re-parented
            // and p.descendants() no longer lists it, so the assertion needs the pid.
            Path pidFile = root.resolve(".nop-ib").resolve("probe-sleep.pid");
            Process p;
            try {
                p = new ProcessBuilder("bash", "-c",
                        "sleep 30 & echo $! > " + pidFile + "; wait")
                        .directory(root.toFile()).start();
            } catch (java.io.IOException e) {
                return 1;
            }
            child.set(p);
            ProcessTracker.register(root, p);
            registered.countDown();
            try {
                return p.waitFor();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return 130;
            }
        };
        BuildJob job = core.submit(repo.toString(), "status", List.of(), false);
        assertTrue(registered.await(30, TimeUnit.SECONDS), "child process spawned");
        // wait until the grand-child sleep exists and its pid is recorded
        Path pidFile = repo.toRealPath().resolve(".nop-ib").resolve("probe-sleep.pid");
        long sleepPid = -1;
        for (int i = 0; i < 100 && sleepPid < 0; i++) {
            if (Files.exists(pidFile))
                sleepPid = Long.parseLong(Files.readString(pidFile).trim());
            else
                Thread.sleep(20);
        }
        assertTrue(sleepPid > 0, "grand-child pid recorded");
        assertEquals("cancelled", core.cancel(job.id), "RUNNING cancel is accepted");
        assertEquals(BuildJob.State.CANCELLED, job.state);
        assertEquals(-1, job.exit, "cancelled job reports exit=-1");
        Process p = child.get();
        for (int i = 0; i < 100 && p.isAlive(); i++)
            Thread.sleep(50);
        assertFalse(p.isAlive(), "direct child killed");
        // the re-parented grand-child must be dead too (tree termination):
        // an empty Optional means the process is gone
        java.util.Optional<ProcessHandle> sleep = ProcessHandle.of(sleepPid);
        assertTrue(sleep.isEmpty() || !sleep.get().isAlive(),
                "grand-children (surefire-parity tree) must be killed too, pid " + sleepPid);
        String log = Files.readString(job.logFile);
        assertTrue(log.contains("cancelled at phase=running"),
                "the cancel point is recorded in the job log: " + log);
    }

    /** QUEUED cancel semantics unchanged (plan 2583 pin kept over 2588 rework). */
    @Test
    void cancelOfQueuedJobWakesAwaiters() throws Exception {
        Path root = Path.of("/fake/cancel-wake");
        ProjectQueue lane = new ProjectQueue();
        ServiceCore core = new ServiceCore(4, lane, io.nop.ib.NopIbMain::run);
        JobRegistry registry = core.registry();
        Object gate = new Object();
        BuildJob head = registry.create("p", "status", root, List.of(), false);
        assertTrue(lane.submit(head, () -> {
            try {
                synchronized (gate) {
                    gate.wait();
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }));
        BuildJob queued = registry.create("p", "test", root, List.of(), true);
        assertTrue(lane.submit(queued, () -> { }));
        long t0 = System.currentTimeMillis();
        assertEquals("cancelled", core.cancel(queued.id), "queued job cancels");
        core.await(queued);
        assertTrue(System.currentTimeMillis() - t0 < 5_000,
                "await must return promptly on cancel (notifyAll)");
        synchronized (gate) {
            gate.notifyAll();
        }
    }
}
