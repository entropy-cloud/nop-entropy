package io.nop.autotest.junit;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.autotest.core.dbsnapshot.AutoTestDbSnapshotConfigs;
import io.nop.autotest.core.dbsnapshot.AutoTestDbSnapshotCopyLifecycle;
import io.nop.autotest.core.dbsnapshot.AutoTestDbSnapshotFileCopy;
import io.nop.core.unittest.BaseTestCase;
import io.nop.dao.api.IDaoProvider;
import jakarta.inject.Inject;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * plan 2722 P2 平台集成测试：独立 builder 固化为 &lt;key&gt;.mv.db + 每方法副本 +
 * AC2 表/索引/列集合全量比对 + 副本 teardown 删除 + 无 fixture 数据。
 *
 * <p>三个方法 = 三个独立容器上下文。方法 1 未命中（builder 建库固化），方法 2/3 命中
 * Files.copy 副本（DDL existsTable 全短路）。前置条件：快照/副本目录干净。
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE)
public class TestDbSnapshotFileCopyLifecycle extends JunitAutoTestCase {

    @Inject
    IDaoProvider daoProvider;

    /** 方法 1 中由原生 initBeans()（DataBaseSchemaInitializer）建库得到的全量 schema 指纹。 */
    private static String NATIVE_INITIALIZER_SCHEMA;

    private void assumeFileCopy() {
        assumeTrue(AutoTestDbSnapshotConfigs.mode() == AutoTestDbSnapshotConfigs.Mode.FILE_COPY,
                "FILE_COPY 模式未启用（nop.autotest.db.snapshot.mode != FILE_COPY）");
    }

    private String jdbcUrl() {
        Object url = BaseTestCase.getTestConfigs().get("nop.datasource.jdbc-url");
        assertTrue(url instanceof String, "localDb 测试必须已配置 JDBC URL");
        return (String) url;
    }

    private Path copyBase() {
        Path base = AutoTestDbSnapshotFileCopy.copyBaseFromUrl(jdbcUrl());
        assertTrue(base != null, "FILE_COPY 模式 URL 应指向 <copyBase>，实际=" + jdbcUrl());
        return base;
    }

    /** 全量 schema 指纹：表 → 列集合 + 索引集合（AC2 minor-1）。 */
    private static Map<String, String[]> schemaFingerprint(String url) throws Exception {
        Map<String, TreeSet<String>> columns = new TreeMap<>();
        Map<String, TreeSet<String>> indexes = new TreeMap<>();
        try (Connection conn = DriverManager.getConnection(url, "sa", "")) {
            try (ResultSet rs = conn.getMetaData().getTables(null, "PUBLIC", "%", new String[]{"TABLE"})) {
                while (rs.next()) {
                    String table = rs.getString("TABLE_NAME").toUpperCase();
                    columns.put(table, new TreeSet<>());
                    indexes.put(table, new TreeSet<>());
                }
            }
            for (String table : columns.keySet()) {
                try (ResultSet rs = conn.getMetaData().getColumns(null, "PUBLIC", table, "%")) {
                    while (rs.next())
                        columns.get(table).add(rs.getString("COLUMN_NAME").toUpperCase()
                                + ":" + rs.getString("TYPE_NAME"));
                }
                try (ResultSet rs = conn.getMetaData().getIndexInfo(null, "PUBLIC", table, false, false)) {
                    while (rs.next()) {
                        String idx = rs.getString("INDEX_NAME");
                        if (idx != null)
                            indexes.get(table).add(idx.toUpperCase());
                    }
                }
            }
        }
        Map<String, String[]> result = new TreeMap<>();
        for (String table : columns.keySet()) {
            result.put(table, new String[]{
                    String.join(",", columns.get(table)),
                    String.join(",", indexes.get(table))
            });
        }
        return result;
    }

    private static String formatSchema(Map<String, String[]> schema) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String[]> e : schema.entrySet()) {
            sb.append(e.getKey()).append("|cols=").append(e.getValue()[0])
                    .append("|idx=").append(e.getValue()[1]).append('\n');
        }
        return sb.toString();
    }

    private static long countRows(String url, String table) throws Exception {
        try (Connection conn = DriverManager.getConnection(url, "sa", "");
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    @Test
    @Order(1)
    public void firstMethodBuildsSnapshotViaInitializer() throws Exception {
        assumeFileCopy();
        assertTrue(jdbcUrl().startsWith("jdbc:h2:file:"), "FILE_COPY URL 必须是 file 库");
        assertFalse(jdbcUrl().contains(".mv.db.mv.db"), "URL base 不得带 .mv.db 后缀");
        assertTrue(Files.exists(Path.of(copyBase() + ".mv.db")), "本方法副本 .mv.db 已生成");
        assertTrue(AutoTestDbSnapshotFileCopy.store().isValid(AutoTestDbSnapshotFileCopy.key()),
                "builder 固化 <key>.mv.db 且 MVStore 头合法");
        assertTrue(AutoTestDbSnapshotFileCopy.EVENTS.stream().anyMatch(e -> e.startsWith("builder-commit:")),
                "方法 1 应产生 builder-commit 事件");
        assertEquals(0, countRows(jdbcUrl(), "T2721_ITEM"), "builder 快照不含 fixture 数据（AC2）");
        // 记录原生 initBeans() 建库结果（未命中态首次建库 = DataBaseSchemaInitializer 原生路径）
        NATIVE_INITIALIZER_SCHEMA = formatSchema(schemaFingerprint(jdbcUrl()));

        // 模拟 per-method fixture 行（导出窗之后）——不得进快照
        try (Connection conn = DriverManager.getConnection(jdbcUrl(), "sa", "");
                Statement st = conn.createStatement()) {
            st.executeUpdate("INSERT INTO T2721_ITEM(ID, CODE) VALUES (1, 'fixture-row')");
        }
        assertEquals(1, countRows(jdbcUrl(), "T2721_ITEM"));
    }

    @Test
    @Order(2)
    public void secondMethodUsesIndependentCopyWithFullSchemaParity() throws Exception {
        assumeFileCopy();
        assertTrue(AutoTestDbSnapshotFileCopy.EVENTS.stream().anyMatch(e -> e.startsWith("copy-deleted:")),
                "方法 1 teardown 应删除副本");
        Path base2 = copyBase();
        assertTrue(Files.exists(Path.of(base2 + ".mv.db")));
        // 活动登记仅含当前方法 1 个副本（方法 1 的已删除）
        assertEquals(1, AutoTestDbSnapshotCopyLifecycle.activeCopies().size(),
                "正常路径活动副本登记仅当前方法 1 个");
        assertTrue(AutoTestDbSnapshotCopyLifecycle.activeCopies().containsKey(base2));
        assertEquals(0, countRows(jdbcUrl(), "T2721_ITEM"), "副本无方法 1 fixture 行（AC2）");

        // AC2 全量比对：原生 initializer 建库（方法 1）vs builder 快照副本（方法 2）
        assertEquals(NATIVE_INITIALIZER_SCHEMA, formatSchema(schemaFingerprint(jdbcUrl())),
                "builder 快照副本 schema 必须等于原生 initializer 建库结果（表+索引+列全量）");
    }

    @Test
    @Order(3)
    public void thirdMethodStillIsolatedAndCleansCopy() throws Exception {
        assumeFileCopy();
        Path base3 = copyBase();
        assertFalse(AutoTestDbSnapshotCopyLifecycle.activeCopies().containsKey(
                AutoTestDbSnapshotCopyLifecycle.newCopyBase(AutoTestDbSnapshotConfigs.copyDir())));
        assertEquals(0, countRows(jdbcUrl(), "T2721_ITEM"));
        // 快照目录仅当前键 1 个 .mv.db 文件（无 builder 临时目录残留）
        assertEquals(1, snapshotFileCount(), "快照目录仅当前键单文件");
    }

    private long snapshotFileCount() throws Exception {
        try (var s = Files.walk(AutoTestDbSnapshotFileCopy.store().getDir())) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".mv.db")).count();
        }
    }
}
