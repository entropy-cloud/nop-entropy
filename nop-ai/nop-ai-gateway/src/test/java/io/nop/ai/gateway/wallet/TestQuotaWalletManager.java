package io.nop.ai.gateway.wallet;

import io.nop.ai.dao.entity.NopAiQuotaWallet;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.ioc.IBeanProvider;
import io.nop.commons.cache.CacheConfig;
import io.nop.commons.cache.LocalCacheProvider;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.datasource.SimpleDataSource;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.seq.UuidSequenceGenerator;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.orm.IOrmSessionFactory;
import io.nop.orm.IOrmTemplate;
import io.nop.orm.dao.OrmDaoProvider;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.factory.DefaultOrmColumnBinderEnhancer;
import io.nop.orm.factory.OrmSessionFactoryBean;
import io.nop.orm.impl.OrmTemplateImpl;
import io.nop.orm.model.IEntityModel;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * plan 2684 Phase 2（rule #25）：QuotaWalletManager 单测（真实 ORM 栈 + 内存 H2，
 * DDL 由 live ORM model 自动建表）。覆盖：day/month periodStartOf 边界、fixed 不折算、
 * 非法 periodType 显式抛错、recordCredit UPSERT 累加（同周期两笔/跨周期新行）、
 * 惰性 init 自 DB、creditUsedOf 无记录 0 直通、时区键生效。
 */
public class TestQuotaWalletManager {

    private SimpleDataSource dataSource;
    private IJdbcTemplate jdbcTemplate;
    private OrmSessionFactoryBean factoryBean;
    private IDaoProvider daoProvider;
    private QuotaWalletManager manager;

    @BeforeAll
    static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    @BeforeEach
    void setUp() {
        clearStaleOrmCache();
        dataSource = new SimpleDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:quota-wallet-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUsername("sa");
        dataSource.setPassword("");

        JdbcFactory factory = new JdbcFactory();
        ITransactionTemplate txn = factory.newTransactionTemplate(dataSource);
        jdbcTemplate = factory.newJdbcTemplate(txn);

        factoryBean = new OrmSessionFactoryBean();
        factoryBean.setJdbcTemplate(jdbcTemplate);
        factoryBean.setBeanProvider(new IBeanProvider() {
            @Override
            public boolean containsBean(String name) {
                return false;
            }

            @Override
            public <T> T getBeanByType(Class<T> clazz) {
                try {
                    return clazz.getDeclaredConstructor().newInstance();
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }

            @Override
            public Object getBean(String name) {
                return null;
            }

            @Override
            public String getBeanScope(String name) {
                return null;
            }
        });
        factoryBean.setGlobalCache(new LocalCacheProvider("quota-wallet", CacheConfig.newConfig(100)));
        factoryBean.setSequenceGenerator(new UuidSequenceGenerator());
        factoryBean.setColumnBinderEnhancer(new DefaultOrmColumnBinderEnhancer());
        factoryBean.init();

        IOrmSessionFactory sessionFactory = factoryBean.getObject();
        IOrmTemplate orm = new OrmTemplateImpl(sessionFactory);
        OrmDaoProvider ormDaoProvider = new OrmDaoProvider();
        ormDaoProvider.setOrmTemplate(orm);
        daoProvider = ormDaoProvider;

        Collection<? extends IEntityModel> tables = sessionFactory.getOrmModel().getEntityModelsInTopoOrder();
        String createSql = new DdlSqlCreator(jdbcTemplate.getDialectForQuerySpace(null))
                .createTables(tables, false);
        jdbcTemplate.executeMultiSql(new io.nop.core.lang.sql.SQL(createSql));

        manager = new QuotaWalletManager();
        manager.setDaoProvider(daoProvider);
        manager.setOrmTemplate(orm);
    }

    @AfterEach
    void tearDown() {
        if (factoryBean != null) {
            factoryBean.destroy();
        }
    }

    // 与 TestUsageQuotaManager 同款：CoreInitialization destroy/re-init 循环后
    // GlobalCacheRegistry 残留上一 static 工厂的 orm-interceptor-cache 注册，
    // 新工厂 register 会 duplicate——反射摘除陈旧注册
    private static void clearStaleOrmCache() {
        try {
            java.lang.reflect.Field field = io.nop.commons.cache.GlobalCacheRegistry.class
                    .getDeclaredField("caches");
            field.setAccessible(true);
            ((java.util.Map<String, ?>) field.get(io.nop.commons.cache.GlobalCacheRegistry.instance()))
                    .remove("orm-interceptor-cache");
        } catch (Exception e) {
            // 反射失败（字段改名等）按无残留处理
        }
    }

    private IEntityDao<NopAiQuotaWallet> dao() {
        return daoProvider.daoFor(NopAiQuotaWallet.class);
    }

    @Test
    void periodStartOf_day_month_boundaries() {
        // day = 本地日；跨日/月首边界（yyyy-MM-dd 字符串口径，review M1）
        assertEquals("2026-12-26", manager.periodStartOf(QuotaWalletManager.PERIOD_DAY,
                LocalDateTime.of(2026, 12, 26, 23, 59)));
        assertEquals("2026-12-27", manager.periodStartOf(QuotaWalletManager.PERIOD_DAY,
                LocalDateTime.of(2026, 12, 27, 0, 0)), "跨日翻篇：00:00 即新周期键");
        assertEquals("2026-12-01", manager.periodStartOf(QuotaWalletManager.PERIOD_MONTH,
                LocalDateTime.of(2026, 12, 31, 23, 59)));
        assertEquals("2027-01-01", manager.periodStartOf(QuotaWalletManager.PERIOD_MONTH,
                LocalDateTime.of(2027, 1, 1, 0, 30)), "跨月翻篇：月首 yyyy-MM-01");
    }

    @Test
    void periodStartOf_fixedNotFolded_andInvalidPeriodFailsLoud() {
        // fixed 不折算（review M1 裁定）：返回 null = 按行内起点等值匹配
        assertNull(manager.periodStartOf(QuotaWalletManager.PERIOD_FIXED,
                LocalDateTime.of(2026, 12, 26, 12, 0)));
        // 非法 periodType 显式抛错（不静默——plan Exit Criteria「无静默跳过」）
        assertThrows(IllegalArgumentException.class,
                () -> manager.periodStartOf("week", LocalDateTime.now()));
    }

    @Test
    void recordCredit_upsertAccumulates_samePeriod() {
        manager.recordCredit("u1", "day", "2026-12-26", 100L);
        manager.recordCredit("u1", "day", "2026-12-26", 50L);

        List<NopAiQuotaWallet> rows = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean());
        assertEquals(1, rows.size(), "同周期聚合为一行（UPSERT）");
        assertEquals(150L, rows.get(0).getCreditUsed(), "creditUsed 累加");
        assertEquals(150L, manager.creditUsedOf("u1", "day", "2026-12-26"), "内存计数同步");
        assertNull(rows.get(0).getCreditLimit(), "creditLimit 不由记账写（null=不限，C7 管理面写入）");
    }

    @Test
    void recordCredit_differentPeriods_separateRows() {
        manager.recordCredit("u2", "day", "2026-12-26", 10L);
        manager.recordCredit("u2", "day", "2026-12-27", 20L);
        manager.recordCredit("u2", "month", "2026-12-01", 30L);

        List<NopAiQuotaWallet> rows = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean());
        assertEquals(3, rows.size(), "异周期分行（唯一键 userId+periodType+periodStart）");
    }

    @Test
    void lazyInit_fromDbExistingRow_major3() {
        // 惰性 init 协议（§3.7）：DB 已有该周期行（管理面预建）→ computeIfAbsent 首问读库值
        IEntityDao<NopAiQuotaWallet> entityDao = dao();
        NopAiQuotaWallet seed = entityDao.newEntity();
        seed.setId("seed-w1");
        seed.setUserId("u3");
        seed.setPeriodType("fixed");
        seed.setPeriodStart("2026-12-25");
        seed.setCreditLimit(1000L);
        seed.setCreditUsed(700L);
        seed.setVersion(1);
        java.sql.Timestamp now = new java.sql.Timestamp(System.currentTimeMillis());
        seed.setCreateTime(now);
        seed.setUpdateTime(now);
        entityDao.saveEntity(seed);

        // 直接查内存（未 recordCredit）：无键 → 0 直通
        assertEquals(0L, manager.creditUsedOf("u3", "fixed", "2026-12-25"));

        // recordCredit 同周期：惰性 init 读库值 700 + 增量 30
        manager.recordCredit("u3", "fixed", "2026-12-25", 30L);
        assertEquals(730L, manager.creditUsedOf("u3", "fixed", "2026-12-25"),
                "内存计数 = DB creditUsed 惰性初始化 + 增量");
        List<NopAiQuotaWallet> rows = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean());
        assertEquals(1, rows.size(), "不新建行（行已存在）");
        assertEquals(730L, rows.get(0).getCreditUsed());
        assertEquals(1000L, rows.get(0).getCreditLimit(), "既有 creditLimit 不被记账覆盖");
    }

    @Test
    void creditUsedOf_noRecord_zeroDirectPass() {
        // 无钱包/无键 = 0（显式裁定：无额度消耗视图，与无行不记账闭环）
        assertEquals(0L, manager.creditUsedOf("nobody", "day", "2026-12-26"));
    }

    @Test
    void recordCredit_zeroCredit_noRow() {
        // 零 credit 不入账（缺表直通形态）
        manager.recordCredit("u4", "day", "2026-12-26", 0L);
        assertTrue(dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean()).isEmpty());
    }

    @Test
    void timezoneConfig_drivesWalletDayBoundary() {
        // 时区键生效（review M2 裁定：钱包日界与计价 slot 日界同旋钮）——钉 effective zone：
        // 配置 Asia/Shanghai → 折算用该区；恢复缺省 → 系统时区（期望值按系统时区独立计算，
        // 不依赖 CI 时区）。periodStartOf 的 LocalDateTime 变体是纯函数（时区由调用方折算，
        // 与 PricingConfigHelper with-timezone 变体同型），键生效面 = costTimeZone()。
        AppConfig.getConfigProvider().assignConfigValue(
                "nop.ai.gateway.cost.timezone", "Asia/Shanghai");
        try {
            assertEquals(java.time.ZoneId.of("Asia/Shanghai"), QuotaWalletManager.costTimeZone(),
                    "cost.timezone 配置驱动钱包日界时区");
        } finally {
            AppConfig.getConfigProvider().assignConfigValue(
                    "nop.ai.gateway.cost.timezone", null);
        }
        assertEquals(java.time.ZoneId.systemDefault(), QuotaWalletManager.costTimeZone(),
                "配置恢复后回系统时区");
    }

    private static void assertTrue(boolean cond) {
        org.junit.jupiter.api.Assertions.assertTrue(cond);
    }
}
