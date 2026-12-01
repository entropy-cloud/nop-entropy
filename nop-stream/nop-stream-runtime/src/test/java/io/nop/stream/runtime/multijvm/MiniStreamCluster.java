/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://github.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.multijvm;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.zaxxer.hikari.HikariDataSource;

import io.nop.commons.util.StringHelper;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.stream.runtime.cluster.ClusterRegistry;
import io.nop.stream.runtime.cluster.JdbcClusterRegistry;
import io.nop.stream.runtime.launch.ClusterLaunchConfig;
import io.nop.stream.runtime.launch.JobCoordinatorMain;
import io.nop.stream.runtime.launch.TaskManagerMain;

/**
 * Stage 42 Phase 2: test-scope process orchestration harness that spawns N
 * TaskManager JVMs + 1 JobCoordinator JVM as real OS processes, against a shared
 * H2 {@code AUTO_SERVER=TRUE} backing store.
 *
 * <p>Spawns processes via {@link ProcessBuilder}:
 * <pre>
 *   {@code java -cp <test-classpath> io.nop.stream.runtime.launch.TaskManagerMain
 *         nodeId=tm-0 jdbcUrl=<shared-h2> topicNamespace=<runId> ...}
 *   {@code java -cp <test-classpath> io.nop.stream.runtime.launch.JobCoordinatorMain
 *         jobId=job-1 jdbcUrl=<shared-h2> topicNamespace=<runId> ...}
 * </pre>
 *
 * <p>The harness:
 * <ul>
 *   <li>allocates a unique {@code runId} (timestamp + counter) so concurrent
 *       cluster instances do not collide (plan guide — deterministic topic
 *       allocation);</li>
 *   <li>provisions the shared H2 DB file under {@code <project-root>/_tmp/}
 *       (AGENTS.md sandbox contract — never system {@code /tmp});</li>
 *   <li>captures each process's stdout/stderr to a prefixed log file so failures
 *       are diagnosable;</li>
 *   <li>health-checks each process by polling the shared {@link JdbcClusterRegistry}
 *       for node registration before returning from {@link #start()};</li>
 *   <li>implements {@link #killTaskManager(String)} / {@link #restartTaskManager(String)}
 *       via {@link Process#destroy()} (SIGTERM) → {@link Process#destroyForcibly()}
 *       after timeout;</li>
 *   <li>{@link #shutdown()} stops every process, asserts they exited, cleans up
 *       the H2 DB file + checkpoint directory.</li>
 * </ul>
 *
 * <p>Test classes use this harness (Phase 3) gated by
 * {@code @EnabledIfSystemProperty("nop.stream.test.multi-jvm.enabled")}.
 */
public class MiniStreamCluster implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(MiniStreamCluster.class);
    private static final AtomicLong RUN_ID_SEQ = new AtomicLong(0L);

    /** Default readiness timeout (single process start + first heartbeat). */
    private static final long DEFAULT_HEALTH_TIMEOUT_MS = 30_000L;
    /** Default SIGTERM → destroyForcibly grace window. */
    private static final long DEFAULT_KILL_GRACE_MS = 5_000L;

    /** Project-root _tmp sandbox (AGENTS.md): never system /tmp. */
    private static final String PROJECT_ROOT_TMP = findProjectRootTmp();

    private final String runId;
    private final Path runDir;
    private final Path dbFile;
    private final String jdbcUrl;
    private final Path defaultCheckpointDir;
    private final String classpath;
    private final String javaExecutable;
    private final String topicNamespace;

    /**
     * Item 14 (restore-rescale drill): optional overrides so a SECOND cluster
     * instance can resume the same job identity — the distributed restore drill
     * stops run 1 (e.g. 2 TMs) and relaunches run 2 (e.g. 3 TMs) against the
     * SAME checkpoint storage directory and job id. Null keeps the per-run
     * defaults ({@code job-<runId>} / {@code <runDir>/checkpoints}).
     */
    private String jobIdOverride;
    private Path checkpointDirOverride;

    private final int taskManagerCount;
    private final long pollIntervalMs;
    private final long healthTimeoutMs;
    private final long killGraceMs;

    private final Map<String, ProcessHandle> taskProcesses = new ConcurrentHashMap<>();

    /**
     * Item 14 (composite-scenario distributed): extra key=value args appended to
     * the JobCoordinator spawn command (e.g. pipelineFactoryClass + scenario
     * parameters). Empty by default (trivial pipeline, Stage 42 baseline).
     */
    private final List<String> extraCoordinatorArgs = new ArrayList<>();

    /**
     * Item 32 (observation surface): extra key=value args appended to EVERY
     * TaskManager spawn command (including restarts — the restart path rebuilds
     * the command from the same state). Empty by default.
     */
    private final List<String> extraTaskManagerArgs = new ArrayList<>();

    /**
     * Item 32 (observation surface): base port for per-TM ops HTTP endpoints
     * (TM {@code tm-<i>} listens on {@code base + i}, deterministically — a
     * restart reuses the SAME port). 0 = disabled (default; legacy behaviour —
     * no TM endpoint). Chosen by the caller to avoid the JC ops ports (default
     * 8901; the exercise harness uses 8931 for the JC and allocates TM ports
     * from 8941).
     */
    private int tmOpsHttpPortBase = 0;

    /**
     * Stage 46: coordinator processes keyed by index ("coordinator-0", "coordinator-1", ...).
     * Index 0 is the primary coordinator (spawned by {@link #start()}); additional
     * coordinators are spawned via {@link #spawnJobCoordinator(int)} for HA failover
     * tests. All coordinators share the same JDBC lease table when HA mode is enabled.
     */
    private final Map<String, Process> coordinatorProcesses = new ConcurrentHashMap<>();
    private HikariDataSource harnessDataSource;
    private IJdbcTemplate harnessJdbcTemplate;
    private JdbcClusterRegistry harnessRegistry;

    public MiniStreamCluster(int taskManagerCount) {
        this(taskManagerCount, DEFAULT_HEALTH_TIMEOUT_MS, DEFAULT_KILL_GRACE_MS, 50L);
    }

    /**
     * Output-count limit (2026-11-30): max run directories retained under
     * mini-stream-cluster/ after a preserved round.
     */
    static final int KEEP_RUN_DIRS = Integer.getInteger(
            "nop.stream.test.multi-jvm.keep-run-dirs", 3);

    public MiniStreamCluster(int taskManagerCount, long healthTimeoutMs, long killGraceMs, long pollIntervalMs) {
        this.runId = System.currentTimeMillis() + "-" + RUN_ID_SEQ.incrementAndGet();
        this.taskManagerCount = taskManagerCount;
        this.healthTimeoutMs = healthTimeoutMs;
        this.killGraceMs = killGraceMs;
        this.pollIntervalMs = pollIntervalMs;

        this.runDir = Paths.get(PROJECT_ROOT_TMP, "mini-stream-cluster", runId);
        this.dbFile = runDir.resolve("cluster.db");
        // AUTO_SERVER=TRUE lets multiple JVMs share one file-based DB on the same
        // machine. AUTO_SERVER_RECONNECT adds robustness if the launcher briefly
        // drops. MODE=MySQL so nop-dao's MySQL dialect applies.
        this.jdbcUrl = "jdbc:h2:file:" + dbFile + ";AUTO_SERVER=TRUE;MODE=MySQL";
        this.defaultCheckpointDir = runDir.resolve("checkpoints");
        this.topicNamespace = "run-" + runId;
        this.classpath = System.getProperty("java.class.path");
        this.javaExecutable = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
    }

    /** The effective checkpoint storage directory (override or per-run default). */
    public Path getCheckpointDir() {
        return checkpointDirOverride != null ? checkpointDirOverride : defaultCheckpointDir;
    }

    /** The effective job id used for the coordinator and checkpoint identity. */
    public String getJobId() {
        return jobIdOverride != null ? jobIdOverride : "job-" + runId;
    }

    /**
     * Item 14 (restore-rescale drill): pins the checkpoint storage directory to a
     * path OUTSIDE this cluster's {@code runDir} so it survives {@link #close()}
     * and can be resumed by a subsequent cluster instance. Must be called before
     * {@link #start()}.
     */
    public synchronized MiniStreamCluster withCheckpointDir(Path dir) {
        if (dir == null) {
            throw new IllegalArgumentException("checkpointDir override must not be null");
        }
        this.checkpointDirOverride = dir;
        return this;
    }

    /**
     * Item 14 (restore-rescale drill): pins the job id so a subsequent cluster
     * instance resumes the same checkpoint identity (storage layout is keyed by
     * job id). Must be called before {@link #start()}.
     */
    public synchronized MiniStreamCluster withJobId(String jobId) {
        if (jobId == null || jobId.isBlank()) {
            throw new IllegalArgumentException("jobId override must not be blank");
        }
        this.jobIdOverride = jobId;
        return this;
    }

    // ==================== Lifecycle ====================

    /**
     * Provisions shared state, spawns N TaskManager JVMs, then spawns the
     * JobCoordinator JVM (non-HA, single-instance). Waits for every process to
     * register before returning. Backwards-compatible with Stage 42 tests.
     */
    public synchronized void start() throws IOException {
        start(false);
    }

    /**
     * Stage 46: provisions shared state, spawns N TaskManager JVMs, then spawns the
     * primary JobCoordinator JVM. When {@code haMode} is true the coordinator runs in
     * leader-gated mode (STANDBY until granted leadership via the shared JDBC lease
     * table); additional coordinators can be spawned via {@link #spawnJobCoordinator(int)}
     * to form an HA cluster.
     */
    public synchronized void start(boolean haMode) throws IOException {
        Files.createDirectories(runDir);
        Files.createDirectories(getCheckpointDir());
        Files.createDirectories(runDir.resolve("logs"));

        // Bootstrap a harness-side JDBC handle so we can query the shared
        // registry for health checks. Uses the same H2 file with AUTO_SERVER.
        initHarnessJdbc();

        // Drop any stale tables so the run is clean.
        dropStreamTablesQuietly();

        // Spawn TaskManagers first so the coordinator sees them on its
        // nodeRegistration wait window.
        for (int i = 0; i < taskManagerCount; i++) {
            String nodeId = "tm-" + i;
            spawnTaskManager(nodeId);
        }

        // Wait for every TM to register in the shared cluster registry.
        List<String> expected = expectedNodeIds();
        waitForNodeRegistration(expected, healthTimeoutMs);

        // Spawn the primary JobCoordinator.
        spawnJobCoordinator(0, haMode);
    }

    public synchronized void restartTaskManager(String nodeId) throws IOException {
        ProcessHandle old = taskProcesses.get(nodeId);
        killTaskManager(nodeId);
        // 确定性替代旧的 200ms「OS 回收」固定窗：killTaskManager 在 SIGTERM 路径已同步
        // await 进程退出（onExit）；超时强杀路径在此按旧句柄条件等待真正退出 ——
        // 进程完全退出（含回收）即 fd/端口/锁等 OS 资源释放的结构性证据。
        // TestAwait 上限仅作进程拒绝退出时的挂死保护。
        if (old != null) {
            io.nop.stream.core.testsupport.TestAwait.until(
                    "killed TM process fully exited (OS resources reclaimed) before respawn",
                    () -> !old.isAlive());
        }
        spawnTaskManager(nodeId);
        waitForNodeRegistration(java.util.Collections.singletonList(nodeId), healthTimeoutMs);
    }

    public synchronized boolean killTaskManager(String nodeId) {
        ProcessHandle handle = taskProcesses.remove(nodeId);
        if (handle == null) {
            LOG.warn("killTaskManager({}): no such process (already gone?)", nodeId);
            return false;
        }
        return terminateProcess(handle, killGraceMs);
    }

    public synchronized boolean killCoordinator() {
        return killCoordinator(0);
    }

    /**
     * Stage 46: kills the coordinator at the given index. Returns false if no such
     * coordinator process exists.
     */
    public synchronized boolean killCoordinator(int index) {
        Process p = coordinatorProcesses.remove(coordinatorKey(index));
        if (p == null) {
            return false;
        }
        return terminateProcess(p.toHandle(), killGraceMs);
    }

    /**
     * Stage 46: spawns an additional coordinator JVM at the given index. Used by HA
     * failover tests to form a multi-coordinator cluster sharing one JDBC lease table.
     * The coordinator runs in HA mode (leader-gated).
     */
    public synchronized Process spawnJobCoordinator(int index) throws IOException {
        return spawnJobCoordinator(index, true);
    }

    private static String coordinatorKey(int index) {
        return "coordinator-" + index;
    }

    @Override
    public synchronized void close() {
        shutdown();
    }

    public synchronized void shutdown() {
        LOG.info("MiniStreamCluster({}) shutting down", runId);
        // Kill coordinators first so they do not retry recovery against dying TMs.
        for (Map.Entry<String, Process> e : new ArrayList<>(coordinatorProcesses.entrySet())) {
            terminateProcess(e.getValue().toHandle(), killGraceMs);
        }
        coordinatorProcesses.clear();
        for (Map.Entry<String, ProcessHandle> e : new ArrayList<>(taskProcesses.entrySet())) {
            terminateProcess(e.getValue(), killGraceMs);
        }
        taskProcesses.clear();

        if (harnessDataSource != null) {
            harnessDataSource.close();
            harnessDataSource = null;
        }
        // NOTE: logs + DB are deleted on shutdown unless preservation is EXPLICITLY
        // requested via -Dnop.stream.test.multi-jvm.preserve-artifacts=true. The
        // MULTI_JVM_GATE marker (run ENABLEMENT) no longer implies preservation —
        // that coupling made every gated round keep a full DEBUG-log artifact set
        // (~25MB/run), accumulating hundreds of MB across multi-round stability
        // verification. Output-count limit: at most KEEP_RUN_DIRS run directories
        // survive under mini-stream-cluster/ (oldest pruned first), so repeated
        // rounds cannot grow the tree without bound even in preserve mode.
        boolean preserve = Boolean.getBoolean("nop.stream.test.multi-jvm.preserve-artifacts");
        if (preserve) {
            pruneRunDirs(KEEP_RUN_DIRS);
        } else if (!java.nio.file.Files.exists(java.nio.file.Path.of("MULTI_JVM_GATE"))) {
            deleteQuietly(runDir);
        } else {
            pruneRunDirs(KEEP_RUN_DIRS);
        }
    }

    /**
     * Output-size guard (2026-11-30 裁定): keeps at most {@code keep} newest run
     * directories under mini-stream-cluster/, pruning older ones first. Each run
     * directory holds full DEBUG logs of coordinator + N TaskManagers (~25MB),
     * so an unbounded tree grows ~25MB per gated round.
     */
    private static void pruneRunDirs(int keep) {
        java.nio.file.Path root = java.nio.file.Path.of(PROJECT_ROOT_TMP, "mini-stream-cluster");
        try (java.util.stream.Stream<java.nio.file.Path> children =
                     java.nio.file.Files.list(root)) {
            java.util.List<java.nio.file.Path> dirs = children
                    .filter(Files::isDirectory)
                    .sorted(java.util.Comparator.comparingInt((java.nio.file.Path p) -> {
                        String name = p.getFileName().toString();
                        int dash = name.lastIndexOf('-');
                        return dash > 0 ? Integer.parseInt(name.substring(dash + 1)) : 0;
                    }).reversed())
                    .collect(java.util.stream.Collectors.toList());
            for (int i = keep; i < dirs.size(); i++) {
                deleteQuietly(dirs.get(i));
            }
        } catch (Exception e) {
            LOG.warn("mini-stream-cluster run-dir prune failed (kept as-is)", e);
        }
    }

    // ==================== Health / inspection ====================

    public Set<String> registeredNodeIds() {
        if (harnessRegistry == null) {
            return java.util.Collections.emptySet();
        }
        try {
            return harnessRegistry.getActiveNodes().stream()
                    .map(io.nop.stream.runtime.cluster.NodeInfo::getNodeId)
                    .collect(Collectors.toSet());
        } catch (Exception e) {
            LOG.warn("registeredNodeIds failed", e);
            return java.util.Collections.emptySet();
        }
    }

    public boolean coordinatorAlive() {
        return coordinatorAlive(0);
    }

    /**
     * Stage 46: returns whether the coordinator at the given index is alive.
     */
    public boolean coordinatorAlive(int index) {
        Process p = coordinatorProcesses.get(coordinatorKey(index));
        return p != null && p.toHandle().isAlive();
    }

    /**
     * Stage 46: returns the number of coordinator processes currently tracked
     * (alive or recently killed but not yet removed).
     */
    public int coordinatorCount() {
        return coordinatorProcesses.size();
    }

    public boolean taskManagerAlive(String nodeId) {
        ProcessHandle h = taskProcesses.get(nodeId);
        return h != null && h.isAlive();
    }

    /**
     * Item 15 (stability exercise): the OS pid of a tracked TaskManager process,
     * or {@code -1} if unknown. The chaos drill's partition-equivalent rounds send
     * SIGSTOP/SIGCONT to this pid (JDBC-polling backend: a paused poller is
     * observation-equivalent to a network partition).
     */
    public long taskManagerPid(String nodeId) {
        ProcessHandle h = taskProcesses.get(nodeId);
        return h != null ? h.pid() : -1L;
    }

    /**
     * Item 15 (stability exercise): the OS pid of a tracked coordinator process,
     * or {@code -1} if unknown (sampler CPU/liveness observation).
     */
    public long coordinatorPid(int index) {
        Process p = coordinatorProcesses.get(coordinatorKey(index));
        return p != null ? p.pid() : -1L;
    }

    public List<String> expectedNodeIds() {
        List<String> ids = new ArrayList<>(taskManagerCount);
        for (int i = 0; i < taskManagerCount; i++) {
            ids.add("tm-" + i);
        }
        return ids;
    }

    /** Returns the path of the captured stdout/stderr log for {@code nodeId}. */
    public Path logFileFor(String nodeId) {
        return runDir.resolve("logs").resolve(nodeId + ".log");
    }

    public String getRunId() {
        return runId;
    }

    /**
     * Item 14 (restore-rescale drill): this cluster's per-run directory (logs + DB
     * live here; the checkpoint dir may be overridden outside it via
     * {@link #withCheckpointDir(Path)}). Tests use it to derive SHARED sibling
     * directories that must survive {@link #close()} across two cluster instances.
     */
    public Path getRunDir() {
        return runDir;
    }

    public String getJdbcUrl() {
        return jdbcUrl;
    }

    public String getTopicNamespace() {
        return topicNamespace;
    }

    public IJdbcTemplate getHarnessJdbcTemplate() {
        return harnessJdbcTemplate;
    }

    /**
     * Returns the harness-side view of the shared cluster registry.
     *
     * <p>Stage 41 D7 (Option B): the return type is the {@link ClusterRegistry}
     * interface (program-to-interface), not the concrete {@link JdbcClusterRegistry}.
     * Under Option B coexistence the harness keeps using {@code JdbcClusterRegistry}
     * as the runtime source of truth — discovery is not wired into the zero-ORM-dep
     * test infra (the real discovery integration is proven by the nop-sys-dao
     * cross-module smoke). Downstream code only needs the interface contract
     * ({@code getActiveNodes} for health checks).
     */
    public ClusterRegistry getHarnessRegistry() {
        return harnessRegistry;
    }

    // ==================== Internals ====================

    private void initHarnessJdbc() {
        harnessDataSource = new HikariDataSource();
        harnessDataSource.setDriverClassName("org.h2.Driver");
        harnessDataSource.setJdbcUrl(jdbcUrl);
        harnessDataSource.setUsername("sa");
        harnessDataSource.setPassword("");
        harnessDataSource.setMaximumPoolSize(2);

        // nop-dao dialect lookup requires CoreInitialization.
        CoreInitialization.initialize();
        JdbcFactory factory = new JdbcFactory();
        harnessJdbcTemplate = factory.newJdbcTemplate(factory.newTransactionTemplate(harnessDataSource));
        harnessRegistry = new JdbcClusterRegistry(harnessJdbcTemplate);
    }

    private void dropStreamTablesQuietly() {
        for (String t : new String[]{
                "nop_stream_task_assignment", "nop_stream_node", "nop_stream_coordinator",
                "nop_stream_msg_queue"}) {
            try {
                harnessJdbcTemplate.executeUpdate(SQL.begin().sql("DROP TABLE IF EXISTS " + t).end());
            } catch (Exception ignored) {
                // best-effort
            }
        }
    }

    private void spawnTaskManager(String nodeId) throws IOException {
        List<String> cmd = buildJavaCommand(TaskManagerMain.class.getName(),
                "nodeId=" + nodeId,
                "jdbcUrl=" + jdbcUrl,
                "topicNamespace=" + topicNamespace,
                "pollIntervalMs=" + pollIntervalMs,
                "capacity=8");
        // Item 32 (observation surface): deterministic per-TM ops endpoint
        // (tm-<i> → base+i) + caller-supplied passthrough args. The restart
        // path rebuilds this command from the same state → same port.
        if (tmOpsHttpPortBase > 0) {
            cmd.add("opsHttpPort=" + taskManagerOpsHttpPort(nodeId));
        }
        cmd.addAll(extraTaskManagerArgs);
        Process p = startProcess(nodeId, cmd);
        taskProcesses.put(nodeId, p.toHandle());
    }

    private Process spawnJobCoordinator(int index, boolean haMode) throws IOException {
        List<String> cmd = buildJavaCommand(JobCoordinatorMain.class.getName(),
                "jobId=" + getJobId(),
                "jdbcUrl=" + jdbcUrl,
                "topicNamespace=" + topicNamespace,
                "checkpointBaseDir=" + getCheckpointDir(),
                "expectedNodeIds=" + String.join(",", expectedNodeIds()),
                "nodeRegistrationTimeoutMs=" + healthTimeoutMs,
                "pollIntervalMs=" + pollIntervalMs,
                "coordinatorId=coordinator-" + index,
                "leaderElectorEnabled=" + haMode,
                "leaderClusterId=job-" + runId,
                "leaderHostId=coordinator-" + index,
                "leaderLeaseMs=3000",
                "leaderCheckIntervalMs=300");
        // Item 14: scenario launch parameters (pipeline factory class, fixture
        // paths, parallelism, checkpoint tuning) ride along verbatim.
        cmd.addAll(extraCoordinatorArgs);
        String label = "coordinator-" + index;
        Process p = startProcess(label, cmd);
        coordinatorProcesses.put(label, p);
        return p;
    }

    /**
     * Item 14: appends extra key=value args to every spawned JobCoordinator
     * command (e.g. {@code pipelineFactoryClass=<fqcn>} plus the scenario
     * factory's own parameters). Must be called before {@link #start()}.
     */
    public synchronized MiniStreamCluster withCoordinatorArg(String arg) {
        if (arg != null && !arg.isBlank()) {
            extraCoordinatorArgs.add(arg);
        }
        return this;
    }

    /**
     * Item 32 (observation surface): appends extra key=value args to every
     * spawned TaskManager command (initial spawns AND
     * {@link #restartTaskManager(String)} — the restart rebuilds from the same
     * state). Must be called before {@link #start()}.
     */
    public synchronized MiniStreamCluster withTaskManagerArg(String arg) {
        if (arg != null && !arg.isBlank()) {
            extraTaskManagerArgs.add(arg);
        }
        return this;
    }

    /**
     * Item 32 (observation surface): enables per-TM ops HTTP endpoints — TM
     * {@code tm-<i>} gets {@code opsHttpPort=base+i} (deterministic, so a
     * restart reuses the same port; fencing/kill drills never change the
     * scrape target). 0 (default) keeps TMs endpoint-free. Must be called
     * before {@link #start()}. Callers must pick a base clear of the JC ops
     * ports (8901 default / 8931 exercise).
     */
    public synchronized MiniStreamCluster withTmOpsHttpPortBase(int base) {
        if (base < 0) {
            throw new IllegalArgumentException("tmOpsHttpPortBase must be >= 0 (got " + base + ")");
        }
        this.tmOpsHttpPortBase = base;
        return this;
    }

    /** Item 32: the configured TM ops HTTP port base (0 = disabled). */
    public int getTmOpsHttpPortBase() {
        return tmOpsHttpPortBase;
    }

    /**
     * Item 32: the ops HTTP port of one tracked TM ({@code base + index}),
     * or -1 when TM endpoints are disabled.
     */
    public int taskManagerOpsHttpPort(String nodeId) {
        if (tmOpsHttpPortBase <= 0) {
            return -1;
        }
        return tmOpsHttpPortBase + taskManagerIndex(nodeId);
    }

    /**
     * Item 32: per-TM ops HTTP ports for the expected node set, keyed by nodeId
     * (the exercise sampler's TM-face enumeration). Empty map when disabled.
     */
    public Map<String, Integer> taskManagerOpsHttpPorts() {
        Map<String, Integer> ports = new LinkedHashMap<>();
        if (tmOpsHttpPortBase <= 0) {
            return ports;
        }
        for (String nodeId : expectedNodeIds()) {
            ports.put(nodeId, taskManagerOpsHttpPort(nodeId));
        }
        return ports;
    }

    private static int taskManagerIndex(String nodeId) {
        int dash = nodeId.lastIndexOf('-');
        if (dash < 0 || dash == nodeId.length() - 1) {
            throw new IllegalArgumentException(
                    "cannot derive TaskManager index from nodeId: " + nodeId + " (expected tm-<i>)");
        }
        try {
            return Integer.parseInt(nodeId.substring(dash + 1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "cannot derive TaskManager index from nodeId: " + nodeId + " (expected tm-<i>)", e);
        }
    }

    private List<String> buildJavaCommand(String mainClass, String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add(javaExecutable);
        cmd.add("-Dnop.stream.test.multi-jvm.child=true");
        cmd.add("-Dnop.core.initialize.max-initialize-level=4500");
        // WI6 恢复收敛专项诊断：父 JVM 的 nop.stream.* 系统属性透传到子 JVM——
        // 子 JVM 不继承父进程系统属性，逐个 -D 无法穿透 harness（与 nop-ib 不透传
        // -D 是同一类问题）。仅透传 nop.stream.* 前缀，避免泄漏无关属性。
        for (String name : System.getProperties().stringPropertyNames()) {
            if (name.startsWith("nop.stream.")) {
                cmd.add("-D" + name + "=" + System.getProperty(name));
            }
        }
        cmd.add("-cp");
        cmd.add(classpath);
        cmd.add(mainClass);
        for (String a : args) {
            cmd.add(a);
        }
        return cmd;
    }

    private Process startProcess(String label, List<String> cmd) throws IOException {
        Path logFile = logFileFor(label);
        ProcessBuilder pb = new ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .redirectOutput(logFile.toFile());
        LOG.info("MiniStreamCluster({}) spawning {}: {}", runId, label, String.join(" ", cmd));
        Process p = pb.start();
        // Drain the (now-redirected)InputStream so the process does not block
        // on a full pipe; redirectOutput handles real output, but the child
        // process handle is returned for liveness checks.
        new Thread(new StreamDrainer(p.getInputStream(), label, logFile), "tm-log-" + label).start();
        return p;
    }

    /**
     * 条件等待：所有期望 TM 注册进共享 registry（外部可观测状态）；进程注册前死亡即
     * fail-fast 抛错（携带日志路径），超时上限仅挂死保护。
     */
    private void waitForNodeRegistration(List<String> expected, long timeoutMs) {
        AtomicReference<Set<String>> lastActive = new AtomicReference<>(java.util.Collections.emptySet());
        try {
            io.nop.stream.core.testsupport.TestAwait.until("all TMs registered in the shared cluster registry",
                    () -> {
                        Set<String> active = registeredNodeIds();
                        lastActive.set(active);
                        if (active.containsAll(expected)) {
                            LOG.info("MiniStreamCluster({}) all TMs registered: {}", runId, active);
                            return true;
                        }
                        Set<String> missing = new java.util.LinkedHashSet<>(expected);
                        missing.removeAll(active);
                        // Fail-fast if a process died during registration.
                        for (String id : new ArrayList<>(missing)) {
                            ProcessHandle h = taskProcesses.get(id);
                            if (h != null && !h.isAlive()) {
                                throw new IllegalStateException("TaskManager " + id
                                        + " exited before registering. Log: " + logFileFor(id));
                            }
                        }
                        return false;
                    }, timeoutMs);
        } catch (AssertionError e) {
            throw new IllegalStateException("Timed out (" + timeoutMs + "ms) waiting for TMs to register. "
                    + "Expected=" + expected + " active=" + lastActive.get(), e);
        }
    }

    private boolean terminateProcess(ProcessHandle handle, long graceMs) {
        if (!handle.isAlive()) {
            return true;
        }
        handle.destroy(); // SIGTERM
        try {
            try {
                handle.onExit().get(graceMs, TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException te) {
                LOG.warn("Process {} did not exit in {}ms; destroying forcibly", handle.pid(), graceMs);
                handle.destroyForcibly();
                return false;
            }
        } catch (Exception e) {
            LOG.warn("Failed to await process {} exit; destroying forcibly", handle.pid(), e);
            handle.destroyForcibly();
            return false;
        }
        return true;
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            java.util.stream.Stream<Path> walk = Files.walk(path);
            try (walk) {
                walk.sorted(java.util.Comparator.reverseOrder())
                        .forEach(p -> {
                            try {
                                Files.deleteIfExists(p);
                            } catch (IOException ignored) {
                                // best-effort
                            }
                        });
            }
        } catch (IOException ignored) {
            // best-effort
        }
    }

    private static String findProjectRootTmp() {
        // Walk up from the working directory looking for the project root (the
        // dir containing pom.xml + AGENTS.md), then use its _tmp/.
        Path cwd = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        Path cursor = cwd;
        for (int i = 0; i < 10; i++) {
            if (Files.exists(cursor.resolve("AGENTS.md")) && Files.exists(cursor.resolve("pom.xml"))) {
                Path tmp = cursor.resolve("_tmp");
                try {
                    Files.createDirectories(tmp);
                } catch (IOException ignored) {
                    // fallthrough; the spawn paths will create as needed
                }
                return tmp.toString();
            }
            cursor = cursor.getParent();
            if (cursor == null) {
                break;
            }
        }
        // Fallback: use the working directory's _tmp.
        Path fallback = cwd.resolve("_tmp");
        try {
            Files.createDirectories(fallback);
        } catch (IOException ignored) {
            // best-effort
        }
        return fallback.toString();
    }

    /**
     * Background drainer that tails the spawned process's redirected stdout to
     * the log file. {@link ProcessBuilder#redirectOutput} handles the bulk of
     * the file write, but we also read the (already-redirected) stream here so
     * the child process can never block on a full pipe between the test JVM and
     * the OS file redirect.
     */
    private static final class StreamDrainer implements Runnable {
        private final InputStream in;
        private final String label;
        private final Path logFile;

        StreamDrainer(InputStream in, String label, Path logFile) {
            this.in = in;
            this.label = label;
            this.logFile = logFile;
        }

        @Override
        public void run() {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    // The ProcessBuilder redirectOutput already wrote the line;
                    // this read just keeps the pipe drained. Optionally surface
                    // a hint in the test log.
                    if (StringHelper.isEmpty(line)) {
                        continue;
                    }
                    LOG.debug("[{}] {}", label, line);
                }
            } catch (IOException e) {
                LOG.debug("Stream drainer for {} ended (log={})", label, logFile, e);
            }
        }
    }
}
