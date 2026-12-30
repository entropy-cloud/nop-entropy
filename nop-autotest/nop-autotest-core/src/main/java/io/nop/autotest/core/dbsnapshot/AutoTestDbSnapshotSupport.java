package io.nop.autotest.core.dbsnapshot;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * plan 2721 P2 接线门面（nop-autotest-junit 调用；放 core 保证依赖方向 junit→core 单向）。
 *
 * <p>时序（D1/D3）：
 * <pre>
 *   NopTestConfigProcessor.process()（beforeAll，localDb 分支）
 *     └─ armForClass(jdbcUrl)：开启态记录本类 mem URL（唯一 gate；关闭态零变化）
 *   JunitAutoTestCase.init()（beforeEach）
 *     ├─ restoreBeforeContainerStart(url)：命中态语句级 RUNSCRIPT 预灌（早于 Hikari 首连）
 *     ├─ initBeans() → container.restart()：@PostConstruct 期 DDL（命中态 existsTable 全短路）+ DataInitInitializer 种子
 *     ├─ exportAfterSchemaReady(url)：导出窗钉死「DDL/种子完成后、initDao() 数据装载前」（D3）
 *     └─ initDao()：per-method fixture 数据装载（不在快照内 → 恢复库无 fixture 数据，AC-2）
 *   JunitAutoTestCase.destroy()（afterEach，complete 之后）
 *     └─ releaseAfterMethod(url)：显式 SHUTDOWN 释放 DB_CLOSE_DELAY=-1 的 mem 驻留（D1-④）
 * </pre>
 *
 * <p>启动期清理（D4-②③）在本类首次启用时执行一次。
 */
public final class AutoTestDbSnapshotSupport {
    static final Logger LOG = LoggerFactory.getLogger(AutoTestDbSnapshotSupport.class);

    private static final AutoTestDbSnapshotStore STORE = new AutoTestDbSnapshotStore(
            AutoTestDbSnapshotConfigs.snapshotDir(), AutoTestDbSnapshotConfigs.Mode.SQL_REPLAY,
            AutoTestDbSnapshotConfigs.maxAgeMillis(), AutoTestDbSnapshotConfigs.maxTotalBytes(),
            AutoTestDbSnapshotConfigs.graceMillis());
    private static final AtomicBoolean CLEANED = new AtomicBoolean();
    private static volatile String KEY;

    /**
     * 本 fork 当前被 arm 的 localDb URL（per-class beforeAll 重置）。null = 未 arm（关闭态/非 localDb）。
     */
    private static volatile String armedJdbcUrl;

    /**
     * 命中/导出事件轨迹（供平台单测断言恢复时序与泄漏释放；每方法记录，仅测试消费）。
     */
    public static final List<String> EVENTS = new CopyOnWriteArrayList<>();

    private AutoTestDbSnapshotSupport() {
    }

    /**
     * NopTestConfigProcessor localDb 分支调用：开启态记下本类 mem URL 并完成启动期清理。
     * 关闭态不调用（调用点自带 isEnabled 判断，保证默认零变化）。
     */
    public static void armForClass(String jdbcUrl) {
        armedJdbcUrl = jdbcUrl;
        if (CLEANED.compareAndSet(false, true)) {
            try {
                STORE.cleanup();
            } catch (Throwable e) {
                LOG.warn("nop.autotest.snapshot.cleanup-fail", e);
            }
        }
    }

    /**
     * beforeAll 后若本类未走 localDb 分支（或类切换），清 arm 防止旧 URL 泄漏到下一类。
     * 由 NopJunitExtension.afterAll 调用。
     */
    public static void disarm() {
        armedJdbcUrl = null;
    }

    public static boolean isArmed() {
        return armedJdbcUrl != null;
    }

    static boolean isArmedFor(String jdbcUrl) {
        return AutoTestDbSnapshotConfigs.mode() == AutoTestDbSnapshotConfigs.Mode.SQL_REPLAY
                && armedJdbcUrl != null && armedJdbcUrl.equals(jdbcUrl) && isMemH2Url(jdbcUrl);
    }

    public static String key() {
        String k = KEY;
        if (k == null) {
            k = AutoTestDbSnapshotKeyBuilder.buildKey();
            KEY = k;
            LOG.info("nop.autotest.snapshot.key:key={}", k);
        }
        return k;
    }

    /**
     * 仅测试可见：重置键缓存/事件轨迹/armed 状态。
     */
    public static void resetForTest() {
        KEY = null;
        armedJdbcUrl = null;
        EVENTS.clear();
    }

    /**
     * 命中态预灌：早于本方法容器 restart / Hikari 首连执行。失败（坏快照）返回 false，由正常
     * 建库路径自愈（D5）。
     */
    public static boolean restoreBeforeContainerStart(String jdbcUrl) {
        if (!isArmedFor(jdbcUrl))
            return false;
        if (STORE.isPresent(key())) {
            EVENTS.add("restore-attempt:" + key());
            boolean ok = STORE.restore(jdbcUrl, key());
            EVENTS.add(ok ? "restore-ok" : "restore-fail");
            return ok;
        }
        EVENTS.add("miss:" + key());
        return false;
    }

    /**
     * D3 导出缝：DDL + DataInitInitializer 完成后、initDao() fixture 装载前调用。
     * 已有快照（命中态）不重复导出。
     */
    public static void exportAfterSchemaReady(String jdbcUrl) {
        if (!isArmedFor(jdbcUrl))
            return;
        if (STORE.isPresent(key()))
            return;
        EVENTS.add("export:" + key());
        STORE.export(jdbcUrl, key());
    }

    /**
     * D1-④：每方法 teardown 强制销毁 mem 库（SHUTDOWN IMMEDIATELY）。普通 SHUTDOWN 在 Hikari
     * 仍持连接时不保证销毁（Execution 偏离记录：erp 实测出现下一方法 RUNSCRIPT "already exists"）。
     */
    public static void releaseAfterMethod(String jdbcUrl) {
        if (!isArmedFor(jdbcUrl))
            return;
        EVENTS.add("shutdown");
        STORE.destroyDb(jdbcUrl);
    }

    public static AutoTestDbSnapshotStore store() {
        return STORE;
    }

    static boolean isMemH2Url(String jdbcUrl) {
        return jdbcUrl != null && jdbcUrl.startsWith("jdbc:h2:mem:");
    }
}
