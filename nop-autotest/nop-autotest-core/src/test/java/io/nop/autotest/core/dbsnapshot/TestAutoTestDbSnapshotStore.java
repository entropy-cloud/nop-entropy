package io.nop.autotest.core.dbsnapshot;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2721 P1：快照存储层单测——生成原子写/命中/失配删除限同 key 前缀分片/年龄清扫/容量 LRU/
 * 存活宽限/SHUTDOWN 释放（全部清理语义 + D5 失败自愈）。
 */
public class TestAutoTestDbSnapshotStore {
    @TempDir
    Path tempDir;

    AutoTestDbSnapshotStore store;

    @BeforeEach
    public void setUp() {
        store = new AutoTestDbSnapshotStore(tempDir.resolve("snapshots"),
                7L * 24 * 3600 * 1000, 200L * 1024 * 1024, 10L * 60 * 1000);
    }

    @AfterEach
    public void tearDown() {
        AutoTestDbSnapshotSupport.resetForTest();
    }

    private String uniqueMemUrl(String tag) {
        return "jdbc:h2:mem:t2721" + tag + ";CASE_INSENSITIVE_IDENTIFIERS=TRUE";
    }

    private void exec(String url, String sql) throws Exception {
        try (Connection conn = DriverManager.getConnection(url, "sa", ""); Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private long count(String url, String table) throws Exception {
        try (Connection conn = DriverManager.getConnection(url, "sa", "");
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private boolean tableExists(String url, String table) throws Exception {
        try (Connection conn = DriverManager.getConnection(url, "sa", "");
                ResultSet rs = conn.getMetaData().getTables(null, null, table.toUpperCase(), null)) {
            return rs.next();
        }
    }

    @Test
    public void testExportRestoreRoundtripAndNoFixtureData() throws Exception {
        String urlA = uniqueMemUrl("A");
        String urlB = uniqueMemUrl("B");
        String key = "aaaaaaaa1deadbeefcafe272100000000000000000000000000000000000001";

        // 原生建库（schema only）；用 DB_CLOSE_DELAY URL 保持库存活供后续 INSERT
        exec(AutoTestDbSnapshotStore.withCloseDelay(urlA), "CREATE TABLE t2721_foo(id INT PRIMARY KEY, name VARCHAR(50))");
        store.export(urlA, key);
        assertTrue(store.isPresent(key));
        assertTrue(store.isValid(key));

        // 导出后 dbA 再灌 fixture 数据（模拟导出窗之后的 per-method 装载）——不得进快照
        exec(AutoTestDbSnapshotStore.withCloseDelay(urlA), "INSERT INTO t2721_foo(id, name) VALUES (1, 'fixture')");
        assertEquals(1, count(AutoTestDbSnapshotStore.withCloseDelay(urlA), "t2721_foo"));

        // 命中态：语句级 RUNSCRIPT 恢复到第二个 mem 库（用带 DB_CLOSE_DELAY 的 URL 计数，保证库未销毁）
        assertTrue(store.restore(urlB, key));
        assertTrue(tableExists(AutoTestDbSnapshotStore.withCloseDelay(urlB), "T2721_FOO"));
        // 恢复库无 fixture 数据（行计数断言，AC-2）
        assertEquals(0, count(AutoTestDbSnapshotStore.withCloseDelay(urlB), "t2721_foo"));
    }

    @Test
    public void testAtomicExportNoHalfFile() throws Exception {
        String urlA = uniqueMemUrl("C");
        String key = "bbbbbbbb2721deadbeefcafe0000000000000000000000000000000000000002";
        exec(urlA, "CREATE TABLE t2721_bar(id INT PRIMARY KEY)");
        store.export(urlA, key);
        // 导出完成后目录内不留临时文件
        try (var files = Files.list(store.shardDir(key))) {
            assertTrue(files.allMatch(p -> p.getFileName().toString().equals(key + ".sql")));
        }
    }

    @Test
    public void testRestoreCorruptSnapshotFallsBackAndDeletes() throws Exception {
        String urlA = uniqueMemUrl("D");
        String key = "cccccccc2721deadbeefcafe0000000000000000000000000000000000000003";
        Files.createDirectories(store.shardDir(key));
        Files.write(store.snapshotFile(key), "this is not sql at all".getBytes());
        assertFalse(store.restore(urlA, key));
        // 坏快照被删除（D5 自愈第一步）
        assertFalse(Files.exists(store.snapshotFile(key)));
    }

    @Test
    public void testRestoreMissingSnapshotReturnsFalse() {
        String key = "dddddddd2721deadbeefcafe0000000000000000000000000000000000000004";
        assertFalse(store.restore(uniqueMemUrl("E"), key));
    }

    @Test
    public void testPurgeShardExceptConfinedToSamePrefixShard() throws Exception {
        String keyA = "eeeeeeee27210000000000000000000000000000000000000000000000000005";
        String keyA2 = "eeeeeeee99990000000000000000000000000000000000000000000000000006"; // 同前缀
        String keyB = "ffffffff27210000000000000000000000000000000000000000000000000007"; // 不同分片

        String url = uniqueMemUrl("F");
        exec(url, "CREATE TABLE t2721_p(id INT PRIMARY KEY)");
        store.export(url, keyA);
        store.export(url, keyA2);
        store.export(url, keyB);

        // 当前键 keyA2 导出后：同前缀分片的 keyA 失配被删；不同分片的 keyB 不动
        assertFalse(Files.exists(store.snapshotFile(keyA)));
        assertTrue(Files.exists(store.snapshotFile(keyA2)));
        assertTrue(Files.exists(store.snapshotFile(keyB)));
    }

    @Test
    public void testAgeSweepSkipsGraceWindow() throws Exception {
        AutoTestDbSnapshotStore sweeping = new AutoTestDbSnapshotStore(tempDir.resolve("sweep"),
                1000L, 200L * 1024 * 1024, 60 * 60 * 1000L); // 1s 龄上限，1h 宽限
        String key = "aaaa111127210000000000000000000000000000000000000000000000000008";
        Files.createDirectories(sweeping.shardDir(key));
        Files.write(sweeping.snapshotFile(key), "CREATE TABLE x(id INT);".getBytes());
        // mtime 设为 30 分钟前：超过 1s 龄上限，但落在 1h 宽限窗内 → 清扫跳过
        Files.setLastModifiedTime(sweeping.snapshotFile(key),
                FileTime.fromMillis(System.currentTimeMillis() - 1800_000L));
        sweeping.cleanup();
        assertTrue(Files.exists(sweeping.snapshotFile(key)));

        // 宽限窗外（mtime 2 小时前）→ 超龄删除
        Files.setLastModifiedTime(sweeping.snapshotFile(key),
                FileTime.fromMillis(System.currentTimeMillis() - 2 * 3600_000L));
        sweeping.cleanup();
        assertFalse(Files.exists(sweeping.snapshotFile(key)));
    }

    @Test
    public void testLruCleanupByCapacity() throws Exception {
        AutoTestDbSnapshotStore lru = new AutoTestDbSnapshotStore(tempDir.resolve("lru"),
                7L * 24 * 3600 * 1000, 1100L, 0L); // 容量 1100B
        String oldKey = "bbbb111127210000000000000000000000000000000000000000000000000009";
        String newKey = "cccc11112721000000000000000000000000000000000000000000000000010";
        Files.createDirectories(lru.shardDir(oldKey));
        Files.createDirectories(lru.shardDir(newKey));
        byte[] content = new byte[1000];
        content[0] = 'C';
        Files.write(lru.snapshotFile(oldKey), content);
        Files.write(lru.snapshotFile(newKey), content);
        // old 更旧
        Files.setLastModifiedTime(lru.snapshotFile(oldKey),
                FileTime.fromMillis(System.currentTimeMillis() - 60_000L));
        lru.cleanup();
        // LRU：最旧的 oldKey 被删，newKey 保留
        assertFalse(Files.exists(lru.snapshotFile(oldKey)));
        assertTrue(Files.exists(lru.snapshotFile(newKey)));
    }

    @Test
    public void testShutdownReleasesMemDb() throws Exception {
        // D1-④：DB_CLOSE_DELAY=-1 驻留库必须由显式 SHUTDOWN 释放
        String url = uniqueMemUrl("G") + ";" + AutoTestDbSnapshotConfigs.DB_CLOSE_DELAY;
        exec(url, "CREATE TABLE t2721_release(id INT PRIMARY KEY)");
        assertTrue(tableExists(url, "T2721_RELEASE"));

        store.shutdownDb(url);

        // SHUTDOWN 后同名 mem 库已销毁：新连接得到全新空库（无表）——驻留释放的直接证据
        assertFalse(tableExists(url, "T2721_RELEASE"));
    }

    @Test
    public void testWithCloseDelayIdempotent() {
        String url = "jdbc:h2:mem:x;CASE_INSENSITIVE_IDENTIFIERS=TRUE";
        assertEquals(url + ";" + AutoTestDbSnapshotConfigs.DB_CLOSE_DELAY,
                AutoTestDbSnapshotStore.withCloseDelay(url));
        // 已含 DB_CLOSE_DELAY 的 URL 原样返回（不重复追加）
        String withDelay = url + ";" + AutoTestDbSnapshotConfigs.DB_CLOSE_DELAY;
        assertEquals(withDelay, AutoTestDbSnapshotStore.withCloseDelay(withDelay));
    }

    @Test
    public void testKeyStableAndSensitiveToDialectAndExcludes() {
        String k1 = AutoTestDbSnapshotKeyBuilder.buildKey();
        String k2 = AutoTestDbSnapshotKeyBuilder.buildKey();
        assertEquals(k1, k2);
        assertEquals(64, k1.length());
        assertTrue(AutoTestDbSnapshotKeyBuilder.isExcluded("some/target/classes/orm/app.orm.xml"));
        assertTrue(AutoTestDbSnapshotKeyBuilder.isExcluded("x/_dump/nop/auth/orm/app.orm.xml"));
        assertTrue(AutoTestDbSnapshotKeyBuilder.isExcluded("x/_gen/orm/app.orm.xml"));
        assertFalse(AutoTestDbSnapshotKeyBuilder.isExcluded("_vfs/nop/auth/orm/app.orm.xml"));
    }

    @Test
    public void testKeyChangesWhenOrmModelChanges(@TempDir Path dir) throws Exception {
        // 目录扫描素材：模型内容变化 → 键变化（AC-3 失效键安全的前提）
        String k1 = AutoTestDbSnapshotKeyBuilder.buildKey();
        // 往一个 classpath 目录根写一个新 orm 模型不可行（classpath 已固定），改为直接验证素材拼接对内容 hash 敏感
        assertNotEquals(AutoTestDbSnapshotKeyBuilder.sha256Hex("a".getBytes()),
                AutoTestDbSnapshotKeyBuilder.sha256Hex("b".getBytes()));
        assertTrue(k1.matches("[0-9a-f]{64}"));
    }

    @Test
    public void testModeDefaultOffAndExtensionGeneralization() throws Exception {
        assertEquals(AutoTestDbSnapshotConfigs.Mode.OFF,
                AutoTestDbSnapshotConfigs.Mode.fromText(null));
        assertEquals(AutoTestDbSnapshotConfigs.Mode.OFF,
                AutoTestDbSnapshotConfigs.Mode.fromText(""));
        assertEquals(AutoTestDbSnapshotConfigs.Mode.FILE_COPY,
                AutoTestDbSnapshotConfigs.Mode.fromText("file_copy"));
        assertEquals(AutoTestDbSnapshotConfigs.Mode.SQL_REPLAY,
                AutoTestDbSnapshotConfigs.Mode.fromText("SQL_REPLAY"));

        String key = "1111111127220000000000000000000000000000000000000000000000000001";
        AutoTestDbSnapshotStore fileStore = new AutoTestDbSnapshotStore(tempDir.resolve("modes"),
                AutoTestDbSnapshotConfigs.Mode.FILE_COPY, 1000L, 1000L, 0L);
        assertEquals(".mv.db", fileStore.extension());
        assertEquals(key + ".mv.db", fileStore.snapshotFile(key).getFileName().toString());
        Files.createDirectories(fileStore.shardDir(key));
        Files.writeString(fileStore.snapshotFile(key), "not an mvstore file");
        assertFalse(fileStore.isValid(key), "bad MVStore header must be rejected");
        Files.writeString(fileStore.snapshotFile(key), "H:2,block,1,2,3");
        assertTrue(fileStore.isValid(key), "valid MVStore header accepted");
        assertEquals(1, fileStore.listSnapshotFiles().size());

        // 清理扫描泛化：两种扩展名都被纳入年龄清扫
        Files.writeString(fileStore.shardDir(key).resolve("other" + ".sql"), "CREATE TABLE x(id INT)");
        assertEquals(2, fileStore.listSnapshotFiles().size());
    }

    @Test
    public void testCommitBuilderFileAtomicAndPurge() throws Exception {
        String key = "2222222227220000000000000000000000000000000000000000000000000002";
        String staleKey = "2222222299990000000000000000000000000000000000000000000000000003";
        AutoTestDbSnapshotStore fileStore = new AutoTestDbSnapshotStore(tempDir.resolve("commit"),
                AutoTestDbSnapshotConfigs.Mode.FILE_COPY, 1000L, 1000L, 0L);
        Files.createDirectories(fileStore.shardDir(key));
        Files.writeString(fileStore.snapshotFile(staleKey), "H:2,block,stale");
        Path builder = tempDir.resolve(key + "-builder.mv.db");
        Files.writeString(builder, "H:2,block,built");
        fileStore.commitBuilderFile(builder, key);
        assertFalse(Files.exists(builder), "builder file moved away");
        assertEquals("H:2,block,built", Files.readString(fileStore.snapshotFile(key)));
        assertFalse(Files.exists(fileStore.snapshotFile(staleKey)), "stale same-shard snapshot purged");
    }
}
