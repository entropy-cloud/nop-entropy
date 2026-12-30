package io.nop.autotest.core.dbsnapshot;

import io.nop.core.initialize.CoreInitialization;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2722 P1/P2：FILE_COPY 核心契约单测（URL 规则 / MVStore 头校验 /
 * 独立 builder 建库固化 / 坏快照删除与自愈回退 / 副本删除登记）。
 */
public class TestAutoTestDbSnapshotFileCopy {
    @TempDir
    Path tempDir;

    @BeforeAll
    public static void initCore() {
        CoreInitialization.initializeTo(io.nop.core.CoreConstants.INITIALIZER_PRIORITY_IOC - 1);
    }

    @AfterAll
    public static void destroyCore() {
        CoreInitialization.destroy();
    }

    @Test
    public void testJdbcUrlBaseHasNoMvDbSuffix() {
        Path base = tempDir.resolve("nop-autotest-db-copy-abc-123-uuid");
        String url = AutoTestDbSnapshotFileCopy.jdbcUrl(base);
        assertTrue(url.startsWith("jdbc:h2:file:"));
        assertTrue(url.endsWith(";CASE_INSENSITIVE_IDENTIFIERS=TRUE"));
        assertFalse(url.contains(".mv.db"));
        assertEquals(base, AutoTestDbSnapshotFileCopy.copyBaseFromUrl(url));
        assertNull(AutoTestDbSnapshotFileCopy.copyBaseFromUrl("jdbc:h2:mem:abc"));
        assertNull(AutoTestDbSnapshotFileCopy.copyBaseFromUrl("jdbc:h2:file:/tmp/other"));
    }

    @Test
    public void testBuilderProducesCleanMvDbSnapshotAndModeOffShortCircuits() throws Exception {
        String key = "3333333327220000000000000000000000000000000000000000000000000001";
        Path snapDir = tempDir.resolve("snapshots");
        Path copyDir = tempDir.resolve("copies");
        String oldSnapDir = System.getProperty(AutoTestDbSnapshotConfigs.SYSPROP_SNAPSHOT_DIR);
        String oldCopyDir = System.getProperty(AutoTestDbSnapshotConfigs.SYSPROP_COPY_DIR);
        String oldMode = System.getProperty(AutoTestDbSnapshotConfigs.SYSPROP_SNAPSHOT_MODE);
        try {
            System.setProperty(AutoTestDbSnapshotConfigs.SYSPROP_SNAPSHOT_DIR, snapDir.toString());
            System.setProperty(AutoTestDbSnapshotConfigs.SYSPROP_COPY_DIR, copyDir.toString());
            System.setProperty(AutoTestDbSnapshotConfigs.SYSPROP_SNAPSHOT_MODE, "OFF");
            // OFF 模式零行为：prepareCopyUrl 返回 null（原生建库路径）
            assertNull(AutoTestDbSnapshotFileCopy.prepareCopyUrl());
            assertFalse(Files.exists(snapDir));

            System.setProperty(AutoTestDbSnapshotConfigs.SYSPROP_SNAPSHOT_MODE, "FILE_COPY");
            AutoTestDbSnapshotFileCopy.resetForTest();
            String url = AutoTestDbSnapshotFileCopy.prepareCopyUrl();
            assertNotNull(url, "FILE_COPY 命中后必须返回 file 副本 URL（自愈失败不得静默）");
            Path base = AutoTestDbSnapshotFileCopy.copyBaseFromUrl(url);
            assertNotNull(base);
            assertTrue(Files.isRegularFile(Path.of(base + ".mv.db")));
            assertTrue(AutoTestDbSnapshotFileCopy.store().isValid(AutoTestDbSnapshotFileCopy.key()));
            assertTrue(AutoTestDbSnapshotCopyLifecycle.activeCopies().containsKey(base));
            // 快照目录仅当前键单文件（builder 临时目录已清）
            try (var s = Files.walk(snapDir)) {
                assertEquals(1, s.filter(Files::isRegularFile).count());
            }
            assertTrue(AutoTestDbSnapshotCopyLifecycle.deleteCopy(base));
            assertFalse(Files.exists(Path.of(base + ".mv.db")));
        } finally {
            for (Path active : new java.util.ArrayList<>(AutoTestDbSnapshotCopyLifecycle.activeCopies().keySet()))
                AutoTestDbSnapshotCopyLifecycle.deleteCopy(active);
            AutoTestDbSnapshotCopyLifecycle.clearForTest();
            AutoTestDbSnapshotFileCopy.resetForTest();
            restore(AutoTestDbSnapshotConfigs.SYSPROP_SNAPSHOT_DIR, oldSnapDir);
            restore(AutoTestDbSnapshotConfigs.SYSPROP_COPY_DIR, oldCopyDir);
            restore(AutoTestDbSnapshotConfigs.SYSPROP_SNAPSHOT_MODE, oldMode);
        }
    }

    @Test
    public void testBadSnapshotDeletedAndRebuilt() throws Exception {
        String key = AutoTestDbSnapshotKeyBuilder.buildKey();
        Path snapDir = tempDir.resolve("bad-snap");
        Path copyDir = tempDir.resolve("bad-copies");
        String oldSnapDir = System.getProperty(AutoTestDbSnapshotConfigs.SYSPROP_SNAPSHOT_DIR);
        String oldCopyDir = System.getProperty(AutoTestDbSnapshotConfigs.SYSPROP_COPY_DIR);
        String oldMode = System.getProperty(AutoTestDbSnapshotConfigs.SYSPROP_SNAPSHOT_MODE);
        try {
            System.setProperty(AutoTestDbSnapshotConfigs.SYSPROP_SNAPSHOT_DIR, snapDir.toString());
            System.setProperty(AutoTestDbSnapshotConfigs.SYSPROP_COPY_DIR, copyDir.toString());
            System.setProperty(AutoTestDbSnapshotConfigs.SYSPROP_SNAPSHOT_MODE, "FILE_COPY");
            AutoTestDbSnapshotFileCopy.resetForTest();
            Path bad = AutoTestDbSnapshotFileCopy.store().snapshotFile(key);
            Files.createDirectories(bad.getParent());
            Files.writeString(bad, "garbage-not-an-mvstore");
            assertFalse(AutoTestDbSnapshotFileCopy.store().isValid(key));
            String url = AutoTestDbSnapshotFileCopy.prepareCopyUrl();
            assertNotNull(url, "坏快照应自愈重建，而非静默回退");
            assertTrue(AutoTestDbSnapshotFileCopy.EVENTS.contains("bad-snapshot:" + key));
            assertTrue(AutoTestDbSnapshotFileCopy.store().isValid(key), "坏快照已被重建为合法 MVStore");
        } finally {
            for (Path active : new java.util.ArrayList<>(AutoTestDbSnapshotCopyLifecycle.activeCopies().keySet()))
                AutoTestDbSnapshotCopyLifecycle.deleteCopy(active);
            AutoTestDbSnapshotCopyLifecycle.clearForTest();
            AutoTestDbSnapshotFileCopy.resetForTest();
            restore(AutoTestDbSnapshotConfigs.SYSPROP_SNAPSHOT_DIR, oldSnapDir);
            restore(AutoTestDbSnapshotConfigs.SYSPROP_COPY_DIR, oldCopyDir);
            restore(AutoTestDbSnapshotConfigs.SYSPROP_SNAPSHOT_MODE, oldMode);
        }
    }

    private static void restore(String key, String value) {
        if (value == null)
            System.clearProperty(key);
        else
            System.setProperty(key, value);
    }
}
