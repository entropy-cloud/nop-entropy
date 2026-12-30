package io.nop.autotest.junit;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.autotest.core.dbsnapshot.AutoTestDbSnapshotSupport;
import io.nop.core.unittest.BaseTestCase;
import io.nop.dao.api.IDaoProvider;
import io.nop.autotest.core.dbsnapshot.AutoTestDbSnapshotConfigs;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * plan 2721 P2 平台集成测试：同键二次上下文命中（AC-2）+ 恢复库无 fixture 数据（行计数=0）+
 * 每方法 SHUTDOWN 释放（D1-④，释放语义本体由 nop-autotest-core TestAutoTestDbSnapshotStore
 * 的 testShutdownReleasesMemDb 单测断言，此处断言每方法 teardown 均产生 SHUTDOWN 事件轨迹）。
 *
 * <p>三个测试方法 = 三个独立容器上下文（container.restart()/方法，同一 fork 串行）。
 * 前置条件：快照目录干净（官方验证运行前 rm -rf target/snapshots-t2721）——方法 1 未命中走原生
 * DDL 并在导出缝导出快照；方法 2/3 命中语句级 RUNSCRIPT 预灌，DDL existsTable 全短路。
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE)
public class TestDbSnapshotLifecycle extends JunitAutoTestCase {

    // 注入 DAO 面（lazy 容器在此触发 nopOrmSessionFactory/DataBaseSchemaInitializer bean 创建 → DDL）
    @Inject
    IDaoProvider daoProvider;

    static final Path SNAPSHOT_DIR = Path.of("target", "snapshots-t2721");

    // 快照特性 opt-in：未开启 sysprop 时整类跳过（Assumption，非失败），保证默认回归零影响
    private void assumeEnabled() {
        assumeTrue(AutoTestDbSnapshotConfigs.isEnabled(), "快照特性未启用（nop.autotest.db.snapshot.enabled=false）");
    }

    private String memUrl() {
        Object url = BaseTestCase.getTestConfigs().get("nop.datasource.jdbc-url");
        assertTrue(url instanceof String, "localDb 测试必须已配置 mem URL");
        return (String) url;
    }

    private long countRows() throws Exception {
        try (Connection conn = DriverManager.getConnection(memUrl(), "sa", "");
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM T2721_ITEM")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private long snapshotFileCount() throws Exception {
        try (var s = Files.walk(SNAPSHOT_DIR)) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".sql")).count();
        }
    }

    @Test
    @Order(1)
    public void firstContextMissBuildsAndExportsSnapshot() throws Exception {
        assumeEnabled();
        // 开启态 URL 标记
        assertTrue(memUrl().contains("DB_CLOSE_DELAY=-1"), "开启态 URL 应附加 DB_CLOSE_DELAY=-1");
        // 未命中 → 导出事件已发生（导出窗 = initBeans 之后、initDao 之前）
        assertTrue(AutoTestDbSnapshotSupport.EVENTS.stream().anyMatch(e -> e.startsWith("export:")),
                "方法 1 应产生快照导出事件（前置条件：快照目录干净）");
        // DDL 已执行；导出窗后、fixture 装载前，恢复库应无行
        assertEquals(0, countRows());
        // 模拟 per-method fixture 装载（导出窗之后）——不得进快照
        try (Connection conn = DriverManager.getConnection(memUrl(), "sa", "");
                Statement st = conn.createStatement()) {
            st.executeUpdate("INSERT INTO T2721_ITEM(ID, CODE) VALUES (1, 'fixture-row')");
        }
        assertEquals(1, countRows());
        // 快照文件已落盘（同键命中前置条件）
        assertTrue(AutoTestDbSnapshotSupport.store().isPresent(AutoTestDbSnapshotSupport.key()));
    }

    @Test
    @Order(2)
    public void secondContextHitsSnapshotWithNoFixtureData() throws Exception {
        assumeEnabled();
        // 方法 1 teardown 的 SHUTDOWN 事件（D1-④ 释放 mem 驻留；同 fork 串行可见）
        assertTrue(AutoTestDbSnapshotSupport.EVENTS.contains("shutdown"), "方法 1 teardown 应执行 SHUTDOWN");
        // 命中态：语句级 RUNSCRIPT 预灌成功
        assertTrue(AutoTestDbSnapshotSupport.EVENTS.contains("restore-ok"), "方法 2 应命中 RUNSCRIPT 预灌");
        // 恢复库无 fixture 数据：方法 1 的 INSERT 行不得进快照（AC-2 行计数断言）
        assertEquals(0, countRows());
    }

    @Test
    @Order(3)
    public void thirdContextStillHitsSnapshotAfterRepeatedShutdownCycle() throws Exception {
        assumeEnabled();
        // 方法 2 的 SHUTDOWN 已销毁 mem 库；方法 3 再次 RUNSCRIPT 预灌命中（每方法独立恢复，隔离不变）
        assertTrue(AutoTestDbSnapshotSupport.EVENTS.contains("restore-ok"));
        assertTrue(AutoTestDbSnapshotSupport.EVENTS.contains("shutdown"));
        assertEquals(0, countRows());
        // 快照目录内只余当前键的快照（AC-4：失配/陈旧分片内文件已清）
        assertEquals(1, snapshotFileCount(), "快照目录应只余当前键快照");
    }
}
