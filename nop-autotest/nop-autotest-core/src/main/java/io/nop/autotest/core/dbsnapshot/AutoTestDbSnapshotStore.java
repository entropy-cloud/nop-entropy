package io.nop.autotest.core.dbsnapshot;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

/**
 * plan 2721 D1/D4/D5: 快照存储层。
 *
 * <p>目录布局：{@code <dir>/<key前8位>/<key>.sql}（同 key 前缀分片，失配删除/清扫均限本分片空间，
 * 防误删其他模块快照）。生成经 {@code SCRIPT TO <tmp>} + 原子改名（防半文件，并发 fork 允许重复导出）；
 * 恢复经语句级 {@code RUNSCRIPT FROM}（URL INIT 方案不可用，见 Baseline）；清理三档：键失配即删
 * （限同前缀分片）、7 天年龄清扫、200MB LRU，全部跳过存活宽限期内的文件（防误删并行 fork 在用快照）。
 */
public final class AutoTestDbSnapshotStore {
    static final Logger LOG = LoggerFactory.getLogger(AutoTestDbSnapshotStore.class);

    static final String JDBC_USER = "sa";
    static final String JDBC_PASSWORD = "";
    static final String DB_CLOSE_DELAY = "DB_CLOSE_DELAY=-1";

    private final Path dir;
    private final long maxAgeMillis;
    private final long maxTotalBytes;
    private final long graceMillis;

    public AutoTestDbSnapshotStore() {
        this(AutoTestDbSnapshotConfigs.snapshotDir(), AutoTestDbSnapshotConfigs.maxAgeMillis(),
                AutoTestDbSnapshotConfigs.maxTotalBytes(), AutoTestDbSnapshotConfigs.graceMillis());
    }

    public AutoTestDbSnapshotStore(Path dir, long maxAgeMillis, long maxTotalBytes, long graceMillis) {
        this.dir = dir;
        this.maxAgeMillis = maxAgeMillis;
        this.maxTotalBytes = maxTotalBytes;
        this.graceMillis = graceMillis;
    }

    public Path getDir() {
        return dir;
    }

    Path shardDir(String key) {
        return dir.resolve(key.substring(0, Math.min(8, key.length())));
    }

    public Path snapshotFile(String key) {
        return shardDir(key).resolve(key + ".sql");
    }

    /**
     * 命中判定：文件存在且非空（轻量校验第一档）。
     */
    public boolean isPresent(String key) {
        Path file = snapshotFile(key);
        try {
            return Files.isRegularFile(file) && Files.size(file) > 0;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * D5 轻量校验：文件存在 + 非空 + 头部形态含 CREATE（SCRIPT TO 产物必含 DDL）。
     */
    public boolean isValid(String key) {
        Path file = snapshotFile(key);
        if (!isPresent(key))
            return false;
        try (Stream<String> lines = Files.lines(file, StandardCharsets.UTF_8)) {
            return lines.limit(20).anyMatch(l -> l.contains("CREATE"));
        } catch (IOException | UncheckedIOException e) {
            return false;
        }
    }

    /**
     * 命中态恢复：对 mem URL（DB_CLOSE_DELAY=-1）先 SHUTDOWN IMMEDIATELY 销毁可能残留的上一方法
     * 库（teardown 的普通 SHUTDOWN 在 Hikari 仍持连接时不保证销毁，见 Execution 偏离记录），再语句级
     * 执行一次 {@code RUNSCRIPT FROM '<snapshot>'}。
     *
     * <p>失败处理（D5，review 执行期修订）：仅当快照内容损坏（坏 SQL）时删除快照；文件缺失
     * （并行 fork 已删除，NoSuchFile/90031）或本地库状态冲突（already exists）不删共享快照，
     * 防止并行 fork 互相触发快照churn；随后 SHUTDOWN IMMEDIATELY 清掉半灌库，返回 false 由
     * 调用方回退原生建库路径（宁可重建不可带病）。
     */
    public boolean restore(String jdbcUrl, String key) {
        if (!isValid(key)) {
            LOG.info("nop.autotest.snapshot.restore-invalid:key={}", key);
            deleteSnapshot(key);
            return false;
        }
        Path file = snapshotFile(key);
        String url = withCloseDelay(jdbcUrl);
        // 前置销毁：清掉上一方法可能残留的同名 mem 库（schema/数据），保证 RUNSCRIPT 落在空库
        destroyDb(url);
        try (Connection conn = DriverManager.getConnection(url, JDBC_USER, JDBC_PASSWORD); //
                Statement st = conn.createStatement()) {
            st.execute("RUNSCRIPT FROM '" + quotePath(file) + "'");
            LOG.info("nop.autotest.snapshot.restore-ok:key={},file={},bytes={}", key, file, Files.size(file));
            return true;
        } catch (SQLException | IOException e) {
            boolean fileGone = hasCause(e, java.nio.file.NoSuchFileException.class)
                    || (e instanceof SQLException && ((SQLException) e).getErrorCode() == 90031);
            boolean dbDirty = e instanceof SQLException && ((SQLException) e).getErrorCode() == 90045;
            LOG.warn("nop.autotest.snapshot.restore-fail:key={},file={},fileGone={},dbDirty={}", key, file, fileGone,
                    dbDirty, e);
            if (!fileGone && !dbDirty) {
                // 快照内容损坏（坏 SQL 等）→ 删除坏快照（D5）
                deleteSnapshot(key);
            }
            destroyDb(url); // 半灌库整体作废：mem 库销毁后后续连接重建空库走原生 DDL
            return false;
        }
    }

    static boolean hasCause(Throwable e, Class<? extends Throwable> type) {
        Throwable cur = e;
        while (cur != null) {
            if (type.isInstance(cur))
                return true;
            cur = cur.getCause() == cur ? null : cur.getCause();
        }
        return false;
    }

    /**
     * 强制销毁 mem 库（含并行打开连接）：SHUTDOWN IMMEDIATELY。连接不可达/库不存在时静默忽略。
     */
    public void destroyDb(String jdbcUrl) {
        try (Connection conn = DriverManager.getConnection(jdbcUrl, JDBC_USER, JDBC_PASSWORD); //
                Statement st = conn.createStatement()) {
            st.execute("SHUTDOWN IMMEDIATELY");
            LOG.debug("nop.autotest.snapshot.destroy-ok:url={}", maskUrl(jdbcUrl));
        } catch (SQLException e) {
            LOG.debug("nop.autotest.snapshot.destroy-skip:url={}", maskUrl(jdbcUrl), e);
        }
    }

    /**
     * 未命中态导出：对已建库执行 {@code SCRIPT TO <tmp>} 后原子改名 {@code <key>.sql}；
     * 然后清扫同前缀分片内其他快照（键失配即删，限同 key 前缀空间，D4-①）。
     */
    public void export(String jdbcUrl, String key) {
        Path finalFile = snapshotFile(key);
        Path tmpFile;
        try {
            Files.createDirectories(finalFile.getParent());
            tmpFile = Files.createTempFile(finalFile.getParent(), key + ".export-", ".sql.tmp");
        } catch (IOException e) {
            LOG.warn("nop.autotest.snapshot.export-prep-fail:key={}", key, e);
            return;
        }
        try (Connection conn = DriverManager.getConnection(jdbcUrl, JDBC_USER, JDBC_PASSWORD); //
                Statement st = conn.createStatement()) {
            st.execute("SCRIPT TO '" + quotePath(tmpFile) + "'");
        } catch (SQLException e) {
            LOG.warn("nop.autotest.snapshot.export-fail:key={}", key, e);
            quietlyDelete(tmpFile);
            return;
        }
        try {
            try {
                Files.move(tmpFile, finalFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmpFile, finalFile, StandardCopyOption.REPLACE_EXISTING);
            }
            LOG.info("nop.autotest.snapshot.export-ok:key={},bytes={}", key, Files.size(finalFile));
        } catch (IOException e) {
            LOG.warn("nop.autotest.snapshot.export-move-fail:key={}", key, e);
            quietlyDelete(tmpFile);
            return;
        }
        purgeShardExcept(key);
    }

    /**
     * D4-①：删除指定键的快照文件（只动本键文件）。
     */
    public void deleteSnapshot(String key) {
        quietlyDelete(snapshotFile(key));
    }

    /**
     * D4-①：同前缀分片内仅保留当前键快照（前缀碰撞的陈旧键失配即删）。失配删除即时执行、
     * 不受宽限窗保护——宽限窗只保护年龄/容量清扫（D4-④），失配键若已在并行 fork 使用，
     * POSIX unlink-while-open 无害；Windows 锁文件时删除失败仅告警，等价于留待清扫。
     */
    public void purgeShardExcept(String key) {
        Path shard = shardDir(key);
        if (!Files.isDirectory(shard))
            return;
        Path keep = snapshotFile(key).getFileName();
        try (Stream<Path> files = Files.list(shard)) {
            files.filter(Files::isRegularFile) //
                    .filter(p -> !p.getFileName().equals(keep)) //
                    .forEach(this::quietlyDelete);
        } catch (IOException e) {
            LOG.debug("nop.autotest.snapshot.purge-shard-fail:shard={}", shard, e);
        }
    }

    /**
     * D4-②③：启动期清扫——超龄删除 + 容量 LRU（mtime 最旧优先），全部跳过宽限期文件。
     * 每个目录每 JVM 只需跑一次（由调用方 AtomicBoolean 把关）。
     */
    public void cleanup() {
        if (!Files.isDirectory(dir))
            return;
        List<Path> files = listSnapshotFiles();
        Instant now = Instant.now();
        long survivingBytes = 0;
        List<Path> survivors = new ArrayList<>();
        for (Path file : files) {
            if (isWithinGrace(file)) {
                survivors.add(file);
                survivingBytes += sizeOf(file);
                continue;
            }
            FileTime mtime = mtimeOf(file);
            if (mtime != null && now.toEpochMilli() - mtime.toMillis() > maxAgeMillis) {
                LOG.info("nop.autotest.snapshot.cleanup-age:file={}", file);
                quietlyDelete(file);
            } else {
                survivors.add(file);
                survivingBytes += sizeOf(file);
            }
        }
        if (survivingBytes <= maxTotalBytes)
            return;
        survivors.sort(Comparator.comparing(this::mtimeOf, Comparator.nullsLast(Comparator.naturalOrder())));
        for (Path file : survivors) {
            if (survivingBytes <= maxTotalBytes)
                break;
            if (isWithinGrace(file))
                continue;
            long size = sizeOf(file);
            LOG.info("nop.autotest.snapshot.cleanup-lru:file={},bytes={}", file, size);
            if (quietlyDelete(file))
                survivingBytes -= size;
        }
    }

    List<Path> listSnapshotFiles() {
        List<Path> result = new ArrayList<>();
        try (Stream<Path> shards = Files.list(dir)) {
            shards.filter(Files::isDirectory).forEach(shard -> {
                try (Stream<Path> files = Files.list(shard)) {
                    files.filter(Files::isRegularFile) //
                            .filter(p -> p.getFileName().toString().endsWith(".sql")) //
                            .forEach(result::add);
                } catch (IOException e) {
                    LOG.debug("nop.autotest.snapshot.list-shard-fail:shard={}", shard, e);
                }
            });
        } catch (IOException e) {
            LOG.debug("nop.autotest.snapshot.list-dir-fail:dir={}", dir, e);
        }
        return result;
    }

    boolean isWithinGrace(Path file) {
        FileTime mtime = mtimeOf(file);
        if (mtime == null)
            return true; // 取不到 mtime 时按宽限保护处理（安全方向）
        return Instant.now().toEpochMilli() - mtime.toMillis() <= graceMillis;
    }

    FileTime mtimeOf(Path file) {
        try {
            return Files.getLastModifiedTime(file);
        } catch (IOException e) {
            return null;
        }
    }

    long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0;
        }
    }

    boolean quietlyDelete(Path file) {
        try {
            return Files.deleteIfExists(file);
        } catch (IOException e) {
            LOG.debug("nop.autotest.snapshot.delete-fail:file={}", file, e);
            return false;
        }
    }

    /**
     * D1-④：每方法 teardown 显式 SHUTDOWN 该 UUID 库——DB_CLOSE_DELAY=-1 的 mem 驻留必须
     * 由本方法强制释放（无 SHUTDOWN 即内存泄漏，AC 硬验收）。SHUTDOWN 必须以 SQL 语句执行
     * （;SHUTDOWN=TRUE 作为 URL setting 在 H2 2.4.240 不合法，90113）。失败仅告警不抛出
     * （teardown 期不打断测试结果）。
     */
    public void shutdownDb(String jdbcUrl) {
        try (Connection conn = DriverManager.getConnection(jdbcUrl, JDBC_USER, JDBC_PASSWORD); //
                Statement st = conn.createStatement()) {
            st.execute("SHUTDOWN");
            LOG.debug("nop.autotest.snapshot.shutdown-ok:url={}", maskUrl(jdbcUrl));
        } catch (SQLException e) {
            // SHUTDOWN 后库已销毁，随后的连接关闭可能报 08006（库已关闭），属预期
            LOG.debug("nop.autotest.snapshot.shutdown-skip:url={}", maskUrl(jdbcUrl), e);
        }
    }

    static String withCloseDelay(String jdbcUrl) {
        if (jdbcUrl.contains(DB_CLOSE_DELAY))
            return jdbcUrl;
        return jdbcUrl + ";" + DB_CLOSE_DELAY;
    }

    static String quotePath(Path file) {
        return file.toAbsolutePath().toString().replace('\\', '/').replace("'", "''");
    }

    static String maskUrl(String jdbcUrl) {
        int semi = jdbcUrl.indexOf(';');
        return semi >= 0 ? jdbcUrl.substring(0, semi) + "...***" : jdbcUrl;
    }

    /**
     * 测试辅助：往指定 mem 库灌一行 fixture 数据（供"恢复库无 fixture 数据"断言使用）。
     */
    public void executeUpdate(String jdbcUrl, String sql) throws SQLException {
        try (Connection conn = DriverManager.getConnection(jdbcUrl, JDBC_USER, JDBC_PASSWORD); //
                Statement st = conn.createStatement()) {
            st.executeUpdate(sql);
        }
    }

    public long countRows(String jdbcUrl, String table) throws SQLException {
        try (Connection conn = DriverManager.getConnection(withCloseDelay(jdbcUrl), JDBC_USER, JDBC_PASSWORD); //
                Statement st = conn.createStatement(); //
                java.sql.ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

}
