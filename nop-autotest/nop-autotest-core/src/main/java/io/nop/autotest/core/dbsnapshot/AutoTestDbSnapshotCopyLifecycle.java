package io.nop.autotest.core.dbsnapshot;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * plan 2722 D4: 每方法 H2 文件副本生命周期（三层自动删除）。
 *
 * <p>副本命名：{@code <copyDir>/nop-autotest-db-copy-<jvmUuid>-<pid>-<methodUuid>.mv.db}
 * （URL base 不带 {@code .mv.db}，避免 H2 生成 {@code .mv.db.mv.db} 空库）。
 * <ul>
 * <li>① 显式删除：{@link #deleteCopy(Path)} 在 teardown 显式释放当前方法数据源后调用；
 * 删除失败必须 WARN + 保留登记，不静默吞。</li>
 * <li>② JVM shutdown hook：清理本 JVM 登记的全部活跃/失败副本。</li>
 * <li>③ 启动孤儿清扫：带 {@code <jvmUuid>-<pid>} 归属标记的副本若 pid 已不存在 → 删；
 * 无归属标记的超过 90 分钟 → 删（覆盖 >26min maven-full 长跑 + 宽限）。</li>
 * </ul>
 */
public final class AutoTestDbSnapshotCopyLifecycle {
    static final Logger LOG = LoggerFactory.getLogger(AutoTestDbSnapshotCopyLifecycle.class);

    public static final String COPY_PREFIX = "nop-autotest-db-copy-";
    public static final String MV_DB_EXT = ".mv.db";
    public static final String TRACE_EXT = ".trace.db";
    /** 无归属标记副本的孤儿年龄阈值（毫秒，plan 2722 D4-③）。 */
    public static final long ORPHAN_AGE_MILLIS = 90L * 60 * 1000;

    private static final String JVM_UUID = UUID.randomUUID().toString().replace("-", "");
    private static final String PID = ProcessHandle.current().pid() + "";
    private static final Map<Path, Boolean> ACTIVE_COPIES = new ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicBoolean HOOK_INSTALLED =
            new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicBoolean ORPHANS_SWEPT =
            new java.util.concurrent.atomic.AtomicBoolean();

    private AutoTestDbSnapshotCopyLifecycle() {
    }

    public static String jvmUuid() {
        return JVM_UUID;
    }

    public static String pid() {
        return PID;
    }

    /** 生成本方法唯一副本 base（不带 .mv.db 后缀，含 jvmUuid + pid 供归属判断）。 */
    public static Path newCopyBase(Path copyDir) {
        return copyDir.resolve(COPY_PREFIX + JVM_UUID + "-" + PID + "-"
                + UUID.randomUUID().toString().replace("-", ""));
    }

    /**
     * 登记副本并幂等安装 shutdown hook（②层）。登记时同时做一次启动孤儿清扫（③层）。
     */
    public static void register(Path base) {
        ACTIVE_COPIES.put(base, Boolean.TRUE);
        if (HOOK_INSTALLED.compareAndSet(false, true)) {
            Runtime.getRuntime().addShutdownHook(new Thread(AutoTestDbSnapshotCopyLifecycle::cleanupOnShutdown,
                    "nop-autotest-db-copy-cleanup"));
        }
        if (ORPHANS_SWEPT.compareAndSet(false, true)) {
            try {
                sweepOrphans(copyDirOf(base), Instant.now(), ORPHAN_AGE_MILLIS);
            } catch (Throwable e) {
                LOG.warn("nop.autotest.snapshot.copy.orphan-sweep-fail", e);
            }
        }
    }

    private static Path copyDirOf(Path base) {
        Path parent = base.getParent();
        return parent == null ? Path.of(".") : parent;
    }

    /**
     * ① 显式删除指定副本（.mv.db + 同 base 的 .trace.db）。失败不静默吞：WARN + 保留登记
     * （shutdown hook 兜底），并返回 false 供调用方记录。
     */
    public static boolean deleteCopy(Path base) {
        boolean ok = true;
        for (String ext : new String[]{MV_DB_EXT, TRACE_EXT}) {
            Path file = Path.of(base + ext);
            if (!Files.exists(file)) {
                ACTIVE_COPIES.remove(base);
                continue;
            }
            try {
                Files.deleteIfExists(file);
                LOG.debug("nop.autotest.snapshot.copy.delete-ok:file={}", file);
            } catch (IOException e) {
                ok = false;
                ACTIVE_COPIES.put(base, Boolean.TRUE);
                LOG.warn("nop.autotest.snapshot.copy.delete-fail:file={}", file, e);
            }
        }
        if (ok)
            ACTIVE_COPIES.remove(base);
        return ok;
    }

    /** ② JVM shutdown hook：逐删本 JVM 登记的全部副本（含先前删除失败者）。 */
    public static void cleanupOnShutdown() {
        for (Path base : new ArrayList<>(ACTIVE_COPIES.keySet())) {
            deleteCopy(base);
        }
    }

    /**
     * ③ 启动孤儿清扫：
     * <ul>
     * <li>带 {@code <jvmUuid>-<pid>} 标记且对应 pid 已不存在 → 删（不误删并行 fork）；</li>
     * <li>无归属标记且 mtime 超过 {@code orphanAgeMillis}（缺省 90min）→ 删；</li>
     * <li>本 JVM 标记或仍存活 pid 的副本一律不动。</li>
     * </ul>
     */
    public static int sweepOrphans(Path copyDir, Instant now, long orphanAgeMillis) {
        if (!Files.isDirectory(copyDir))
            return 0;
        int removed = 0;
        List<Path> candidates = new ArrayList<>();
        try (Stream<Path> files = Files.list(copyDir)) {
            files.filter(Files::isRegularFile).forEach(candidates::add);
        } catch (IOException e) {
            LOG.debug("nop.autotest.snapshot.copy.sweep-list-fail:dir={}", copyDir, e);
            return 0;
        }
        for (Path file : candidates) {
            String name = file.getFileName().toString();
            if (!name.startsWith(COPY_PREFIX))
                continue;
            String stem = name.endsWith(MV_DB_EXT)
                    ? name.substring(0, name.length() - MV_DB_EXT.length())
                    : (name.endsWith(TRACE_EXT) ? name.substring(0, name.length() - TRACE_EXT.length()) : null);
            if (stem == null)
                continue;
            String owner = ownerOf(stem);
            boolean delete;
            if (owner == null) {
                FileTime mtime = mtimeOf(file);
                delete = mtime != null && now.toEpochMilli() - mtime.toMillis() > orphanAgeMillis;
            } else {
                int sep = owner.indexOf('-');
                if (sep <= 0)
                    continue;
                String tagJvm = owner.substring(0, sep);
                String tagPid = owner.substring(sep + 1);
                if (tagJvm.equals(JVM_UUID) || tagPid.equals(PID))
                    continue; // 本 JVM/本进程的副本绝不删
                delete = !pidAlive(tagPid);
            }
            if (delete) {
                try {
                    Files.deleteIfExists(file);
                    removed++;
                    LOG.info("nop.autotest.snapshot.copy.orphan-removed:file={}", file);
                } catch (IOException e) {
                    LOG.warn("nop.autotest.snapshot.copy.orphan-delete-fail:file={}", file, e);
                }
            }
        }
        return removed;
    }

    /** 返回 {@code <jvmUuid>-<pid>} 归属标记，无标记返回 null。 */
    public static String ownerOf(String copyBaseName) {
        String prefix = COPY_PREFIX;
        if (!copyBaseName.startsWith(prefix))
            return null;
        String rest = copyBaseName.substring(prefix.length());
        int firstDash = rest.indexOf('-');
        if (firstDash <= 0)
            return null;
        String jvm = rest.substring(0, firstDash);
        String tail = rest.substring(firstDash + 1);
        int secondDash = tail.indexOf('-');
        if (secondDash <= 0)
            return null;
        String pid = tail.substring(0, secondDash);
        if (!jvm.matches("[0-9a-f]{32}") || !pid.matches("[0-9]+"))
            return null;
        return jvm + "-" + pid;
    }

    static boolean pidAlive(String pid) {
        try {
            return ProcessHandle.of(Long.parseLong(pid)).map(ProcessHandle::isAlive).orElse(false);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    static FileTime mtimeOf(Path file) {
        try {
            return Files.getLastModifiedTime(file);
        } catch (IOException e) {
            return null;
        }
    }

    /** 仅测试可见：活动登记快照（不可修改）。 */
    public static Map<Path, Boolean> activeCopies() {
        return Map.copyOf(ACTIVE_COPIES);
    }

    /** 仅测试可见：清空登记（shutdown hook 保留）。 */
    public static void clearForTest() {
        ACTIVE_COPIES.clear();
    }
}
