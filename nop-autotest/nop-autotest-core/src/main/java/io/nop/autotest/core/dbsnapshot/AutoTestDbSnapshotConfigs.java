package io.nop.autotest.core.dbsnapshot;

import java.nio.file.Path;

/**
 * plan 2721: opt-in DB schema 快照复用的配置常量与读取入口。
 *
 * <p>默认全部关闭（sysprop 缺省 false），不设置时行为与现状逐字节一致（AC-1）。
 */
public final class AutoTestDbSnapshotConfigs {
    /**
     * 总开关：opt-in，缺省 false，零迁移。
     */
    public static final String SYSPROP_SNAPSHOT_ENABLED = "nop.autotest.db.snapshot.enabled";

    /**
     * 快照目录，缺省 java.io.tmpdir 下（v1 唯一落盘产物 = 快照 .sql）。
     */
    public static final String SYSPROP_SNAPSHOT_DIR = "nop.autotest.db.snapshot.dir";

    /**
     * 快照最大保留年龄（毫秒），缺省 7 天（D4-②）。
     */
    public static final String SYSPROP_MAX_AGE_MILLIS = "nop.autotest.db.snapshot.max-age-millis";
    public static final long DEFAULT_MAX_AGE_MILLIS = 7L * 24 * 60 * 60 * 1000;

    /**
     * 快照目录容量上限（字节），超出按 LRU（mtime 最旧优先）清扫，缺省 200MB（D4-③）。
     */
    public static final String SYSPROP_MAX_TOTAL_BYTES = "nop.autotest.db.snapshot.max-total-bytes";
    public static final long DEFAULT_MAX_TOTAL_BYTES = 200L * 1024 * 1024;

    /**
     * 存活宽限期（毫秒）：清扫跳过最近 N 毫秒内 mtime 的文件，防误删并行 fork 正在使用的快照（D4-④）。
     */
    public static final String SYSPROP_GRACE_MILLIS = "nop.autotest.db.snapshot.grace-millis";
    public static final long DEFAULT_GRACE_MILLIS = 10L * 60 * 1000;

    /**
     * H2 mem 驻留参数：开启态附加到 localDb URL 使语句级 RUNSCRIPT 预灌库跨连接存活
     * （每方法 teardown 由 AutoTestDbSnapshotSupport.releaseAfterMethod 显式 SHUTDOWN 释放，D1-④）。
     */
    public static final String DB_CLOSE_DELAY = "DB_CLOSE_DELAY=-1";

    private AutoTestDbSnapshotConfigs() {
    }

    public static boolean isEnabled() {
        return Boolean.getBoolean(SYSPROP_SNAPSHOT_ENABLED);
    }

    public static Path snapshotDir() {
        String dir = System.getProperty(SYSPROP_SNAPSHOT_DIR);
        if (dir == null || dir.isEmpty()) {
            dir = System.getProperty("java.io.tmpdir", ".") + "/nop-autotest-db-snapshot";
        }
        return Path.of(dir);
    }

    public static long maxAgeMillis() {
        return Long.getLong(SYSPROP_MAX_AGE_MILLIS, DEFAULT_MAX_AGE_MILLIS);
    }

    public static long maxTotalBytes() {
        return Long.getLong(SYSPROP_MAX_TOTAL_BYTES, DEFAULT_MAX_TOTAL_BYTES);
    }

    public static long graceMillis() {
        return Long.getLong(SYSPROP_GRACE_MILLIS, DEFAULT_GRACE_MILLIS);
    }
}
