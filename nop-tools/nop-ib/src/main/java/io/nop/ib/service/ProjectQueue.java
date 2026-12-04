package io.nop.ib.service;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Per-project serialization (design 07 IB-S3): one single-threaded executor per
 * canonical repo root. Concurrent submissions to the same project line up FIFO
 * and run one at a time — concurrent writes to one worktree's target/ are the
 * footgun this exists to prevent, so the caller never needs its own locking.
 * Depth is bounded: enqueue beyond {@link #MAX_QUEUE} is an explicit rejection,
 * never a silent drop.
 *
 * <p>audit IB-A-012 (plan 2602): idle lanes are reclaimed — a lane whose queue
 * has been empty past {@link #IDLE_TTL_MILLIS} is shut down and removed, so a
 * multi-project shared service no longer accumulates one live thread per repo
 * root it has ever touched. Reclamation is atomic with submission (both go
 * through {@code lanes.compute}), so a submit racing the reaper either recreates
 * the lane or lands on the surviving one — never a RejectedExecutionException.
 */
public final class ProjectQueue {
    public static final int MAX_QUEUE = 32;
    /** idle TTL for lane reclamation (audit IB-A-012). */
    public static final long IDLE_TTL_MILLIS = 10 * 60 * 1000L;

    private static final class Lane {
        final ExecutorService executor;
        volatile long lastActivityAt = System.currentTimeMillis();

        Lane(Path root) {
            this.executor = Executors.newSingleThreadExecutor(task -> {
                Thread t = new Thread(task, "nop-ib-build-" + root);
                t.setDaemon(true);
                return t;
            });
        }
    }

    private final Map<Path, Lane> lanes = new ConcurrentHashMap<>();
    private final Map<Path, Integer> depth = new ConcurrentHashMap<>();
    /** cmd of the job currently executing on the lane (wave 11 observability). */
    private final Map<Path, String> runningCmd = new ConcurrentHashMap<>();
    /** the job currently executing on the lane — links /v1/queue to /v1/job/{id}. */
    private final Map<Path, BuildJob> runningJob = new ConcurrentHashMap<>();

    /** @return false when the lane is full (caller must reject explicitly). */
    public boolean submit(BuildJob job, Runnable execution) {
        Integer d = depth.compute(job.repoRoot, (k, v) -> v == null ? 1 : v + 1);
        if (d > MAX_QUEUE) {
            depth.compute(job.repoRoot, (k, v) -> v - 1);
            return false;
        }
        // audit IB-A-012: creation and reclamation both run inside lanes.compute,
        // so a racing reaper cannot shut down a lane that submit just chose — the
        // winner of the compute is always a live lane this submit can execute on
        Lane[] chosen = new Lane[1];
        lanes.compute(job.repoRoot, (root, existing) -> {
            if (existing == null || existing.executor.isShutdown()) {
                // a shutdown lane must be replaced: submit would be rejected
                existing = new Lane(root);
            }
            existing.lastActivityAt = System.currentTimeMillis();
            chosen[0] = existing;
            return existing;
        });
        Lane lane = chosen[0];
        lane.executor.execute(() -> {
            try {
                if (job.state == BuildJob.State.CANCELLED)
                    return;
                runningCmd.put(job.repoRoot, job.cmd);
                runningJob.put(job.repoRoot, job);
                execution.run();
            } finally {
                runningCmd.remove(job.repoRoot, job.cmd);
                runningJob.remove(job.repoRoot, job);
                Integer left = depth.compute(job.repoRoot, (k, v) -> v == null ? 0 : v - 1);
                if (left != null && left == 0) {
                    Lane l = lanes.get(job.repoRoot);
                    if (l != null)
                        l.lastActivityAt = System.currentTimeMillis();
                }
            }
        });
        return true;
    }

    /**
     * audit IB-A-012: reclaim lanes idle past the TTL (called from the service
     * reaper). A root with queued or running work is never touched; idle roots
     * lose their thread and their depth bookkeeping atomically.
     *
     * @return number of lanes reclaimed
     */
    public int reapIdleLanes(long now) {
        int reclaimed = 0;
        for (Map.Entry<Path, Lane> e : lanes.entrySet()) {
            Path root = e.getKey();
            Integer d = depth.get(root);
            if (d != null && d != 0)
                continue; // active or queued work: not idle
            Lane lane = e.getValue();
            if (runningCmd.containsKey(root) || runningJob.containsKey(root))
                continue;
            boolean[] removed = {false};
            lanes.compute(root, (k, existing) -> {
                if (existing == lane && now - lane.lastActivityAt >= IDLE_TTL_MILLIS) {
                    removed[0] = true;
                    return null; // remove from the map inside the same compute
                }
                return existing;
            });
            if (removed[0]) {
                lane.executor.shutdownNow();
                // drop stale bookkeeping for the reclaimed root
                depth.remove(root, 0);
                reclaimed++;
            }
        }
        return reclaimed;
    }

    /** Active + queued count for one root (queue observability). */
    public int pending(Path root) {
        Integer d = depth.get(root);
        return d == null ? 0 : d;
    }

    /** Queued-only depth for one root: pending minus the job currently running (0 when idle). */
    public int queuedDepth(Path root) {
        int p = pending(root);
        return runningCmd.containsKey(root) ? Math.max(0, p - 1) : p;
    }

    /** @return cmd of the job executing on this lane, null when idle. */
    public String runningCmd(Path root) {
        return runningCmd.get(root);
    }

    /** @return the job executing on this lane, null when idle (observability link). */
    public BuildJob runningJob(Path root) {
        return runningJob.get(root);
    }

    /** All lane roots currently tracked. */
    public java.util.Set<Path> laneRoots() {
        java.util.Set<Path> out = new java.util.LinkedHashSet<>(lanes.keySet());
        out.addAll(depth.keySet());
        return out;
    }

    public int pendingTotal() {
        int sum = 0;
        for (Integer d : depth.values())
            sum += d;
        return sum;
    }
}
