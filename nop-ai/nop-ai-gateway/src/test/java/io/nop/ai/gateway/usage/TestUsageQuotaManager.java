package io.nop.ai.gateway.usage;

import io.nop.ai.dao.entity.NopAiQuotaWallet;
import io.nop.ai.dao.entity.NopAiUsageAggregate;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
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
import io.nop.gateway.core.auth.GatewayTokenIdentity;
import io.nop.gateway.core.auth.IGatewayTokenResolver;
import io.nop.gateway.core.context.IGatewayContext;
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

import java.util.Collection;
import java.util.List;

import static io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_QUOTA_EXCEEDED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2675 WI7 Phase 1（rule #25）：UsageQuotaManager 单测（真实 ORM 栈 + 内存 H2，
 * DDL 由 live ORM model 生成）。覆盖：
 * <ul>
 *   <li>聚合写入：UPSERT 同键累加、异键分行、请求计数 +1（usage 缺失按 0 记的显式裁定）；</li>
 *   <li>配额预检：超限 429 专用码 / 未超限直通 / null 不限直通 / tokenHash null 直通 /
 *       无 userPrincipal 直通 / 惰性 DB 初始化（窗口首现读库值）；</li>
 *   <li>固定栅格窗：windowStartOf 对齐 epoch；跨窗（大 windowMs 边界）自然重置；</li>
 *   <li>usage 三元组抽取（wire 形态 + 缺失 null）。</li>
 * </ul>
 */
public class TestUsageQuotaManager {

    private SimpleDataSource dataSource;
    private IJdbcTemplate jdbcTemplate;
    private OrmSessionFactoryBean factoryBean;
    private IOrmTemplate orm;
    private IDaoProvider daoProvider;
    private UsageQuotaManager manager;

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
        dataSource.setUrl("jdbc:h2:mem:usage-quota-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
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
                    throw new IllegalStateException("cannot instantiate " + clazz.getName(), e);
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
        factoryBean.setGlobalCache(new LocalCacheProvider("usage-quota", CacheConfig.newConfig(100)));
        factoryBean.setSequenceGenerator(new UuidSequenceGenerator());
        factoryBean.setColumnBinderEnhancer(new DefaultOrmColumnBinderEnhancer());
        factoryBean.init();

        IOrmSessionFactory sessionFactory = factoryBean.getObject();
        orm = new OrmTemplateImpl(sessionFactory);
        OrmDaoProvider ormDaoProvider = new OrmDaoProvider();
        ormDaoProvider.setOrmTemplate(orm);
        daoProvider = ormDaoProvider;

        Collection<? extends IEntityModel> tables = sessionFactory.getOrmModel().getEntityModelsInTopoOrder();
        String createSql = new DdlSqlCreator(jdbcTemplate.getDialectForQuerySpace(null))
                .createTables(tables, false);
        jdbcTemplate.executeMultiSql(new io.nop.core.lang.sql.SQL(createSql));

        manager = new UsageQuotaManager();
        manager.setDaoProvider(daoProvider);
        manager.setOrmTemplate(orm);
    }

    @AfterEach
    void tearDown() {
        if (factoryBean != null) {
            factoryBean.destroy();
        }
        // plan 2689 B1：cost.enabled 用后复位缺省 off（显式 on 底座不外泄同 fork 其它用例）
        setCostEnabled(false);
    }

    private IEntityDao<NopAiUsageAggregate> dao() {
        return daoProvider.daoFor(NopAiUsageAggregate.class);
    }

    private static IGatewayContext contextWithPrincipal(String userId, String tokenHash, Long quotaLimit) {
        IGatewayContext ctx = new io.nop.gateway.core.context.GatewayContextImpl();
        ctx.setAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL,
                new GatewayTokenIdentity(userId, List.of(), null, null, quotaLimit, tokenHash));
        return ctx;
    }

    @Test
    void record_upsertsAggregates_sameKeyAccumulates() {
        IGatewayContext ctx = contextWithPrincipal("u1", "hash-u1", null);
        manager.record(ctx, "cost-off", "acct-a", "m1", 10, 5, 15);
        manager.record(ctx, "cost-off", "acct-a", "m1", 7, 3, 10);

        List<NopAiUsageAggregate> rows = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean());
        assertEquals(1, rows.size(), "同 (userId, accountKey, model, window) 聚合为一行");
        NopAiUsageAggregate row = rows.get(0);
        assertEquals(17L, row.getPromptTokens());
        assertEquals(8L, row.getCompletionTokens());
        assertEquals(25L, row.getTotalTokens());
        assertEquals(2L, row.getRequestCount());
    }

    @Test
    void record_differentKeys_separateRows() {
        IGatewayContext ctx = contextWithPrincipal("u2", "hash-u2", null);
        manager.record(ctx, "cost-off", "acct-a", "m1", 1, 1, 2);
        manager.record(ctx, "cost-off", "acct-b", "m1", 2, 2, 4);
        manager.record(ctx, "cost-off", "acct-a", "m2", 3, 3, 6);

        List<NopAiUsageAggregate> rows = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean());
        assertEquals(3, rows.size(), "异键分行（D3 聚合键）");
    }

    @Test
    void record_missingUsage_recordsZeroTokens_plusRequestCount_rule24() {
        // rule #24 显式裁定：usage 缺失按 0 记（请求计数仍 +1），不留 TODO
        IGatewayContext ctx = contextWithPrincipal("u3", "hash-u3", null);
        manager.record(ctx, "cost-off", "acct-a", "m1", 0, 0, 0);
        List<NopAiUsageAggregate> rows = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean());
        assertEquals(1, rows.size());
        assertEquals(0L, rows.get(0).getTotalTokens());
        assertEquals(1L, rows.get(0).getRequestCount());
    }

    @Test
    void record_noPrincipal_explicitSkip() {
        // 无身份（直通形态）：显式跳记（无归属键），不抛错不产生行
        IGatewayContext ctx = new io.nop.gateway.core.context.GatewayContextImpl();
        manager.record(ctx, "cost-off", "acct-a", "m1", 1, 1, 2);
        assertTrue(dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean()).isEmpty());
    }

    @Test
    void checkQuota_overLimit_throws429DedicatedCode() {
        IGatewayContext ctx = contextWithPrincipal("u4", "hash-u4", 10L);
        manager.record(ctx, "cost-off", "acct-a", "m1", 4, 6, 10);
        NopException ex = assertThrows(NopException.class,
                () -> manager.checkQuota(identityOf(ctx)));
        assertEquals(ERR_AI_GATEWAY_QUOTA_EXCEEDED.getErrorCode(), ex.getErrorCode(),
                "D2 专用码（mapper 429/insufficient_quota 分支的输入）");
        assertEquals(429, ex.getStatus());
    }

    @Test
    void checkQuota_underLimit_passes() {
        GatewayTokenIdentity identity = new GatewayTokenIdentity("u5", List.of(), null, null, 100L, "hash-u5");
        manager.record(contextWithPrincipal("u5", "hash-u5", 100L), "cost-off", "acct-a", "m1", 1, 1, 2);
        manager.checkQuota(identity);
    }

    @Test
    void checkQuota_nullLimit_passes_zeroRegression() {
        GatewayTokenIdentity identity = new GatewayTokenIdentity("u6", List.of(), null, null, null, "hash-u6");
        manager.record(contextWithPrincipal("u6", "hash-u6", null), "cost-off", "acct-a", "m1", 5, 5, 10);
        manager.checkQuota(identity);
    }

    @Test
    void checkQuota_nullIdentity_passes_noPrincipalNail() {
        // 「无 userPrincipal 直通」钉子（rule #25，并入配额预检单测）
        manager.checkQuota(null);
    }

    @Test
    void checkQuota_nullTokenHash_passes_noCarrier() {
        GatewayTokenIdentity identity = new GatewayTokenIdentity("u7", List.of(), null, null, 5L, null);
        manager.checkQuota(identity);
    }

    @Test
    void checkQuota_lazyInit_fromDbWindowRows_major3() {
        // Major-3 协议：窗口键首现 → 从 DB 窗口行读初始值（重启前已落库的用量重新生效）
        long windowStart = manager.windowStartOf(System.currentTimeMillis());
        IEntityDao<NopAiUsageAggregate> entityDao = dao();
        NopAiUsageAggregate row = entityDao.newEntity();
        row.setId("seed-1");
        row.setUserId("u8");
        row.setAccountKey("acct-a");
        row.setModel("m1");
        row.setWindowStart(new java.sql.Timestamp(windowStart));
        row.setPromptTokens(0L);
        row.setCompletionTokens(0L);
        row.setTotalTokens(30L);
        row.setRequestCount(3L);
        row.setVersion(1);
        entityDao.saveEntity(row);

        GatewayTokenIdentity identity = new GatewayTokenIdentity("u8", List.of(), null, null, 30L, "hash-u8");
        NopException ex = assertThrows(NopException.class, () -> manager.checkQuota(identity));
        assertEquals(ERR_AI_GATEWAY_QUOTA_EXCEEDED.getErrorCode(), ex.getErrorCode(),
                "惰性初始化：DB 已有窗口用量 30 >= limit 30 → 预检拒绝");
    }

    @Test
    void windowStart_fixedGrid_floorAligned() {
        manager.setWindowMs(1000L);
        assertEquals(0L, manager.windowStartOf(999L));
        assertEquals(1000L, manager.windowStartOf(1000L));
        assertEquals(1000L, manager.windowStartOf(1999L));
        assertEquals(1000L, manager.windowStartOf(1500L));
    }

    @Test
    void checkQuota_windowRollOver_resetsCounter() {
        // 固定栅格窗跨窗自然重置：窗口 1 内打满 → 计数器换键后归零直通（窗口起点前移模拟）
        manager.setWindowMs(Long.MAX_VALUE / 4);
        GatewayTokenIdentity identity = new GatewayTokenIdentity("u9", List.of(), null, null, 5L, "hash-u9");
        IGatewayContext ctx = contextWithPrincipal("u9", "hash-u9", 5L);
        manager.record(ctx, "cost-off", "acct-a", "m1", 0, 0, 5L);
        NopException ex = assertThrows(NopException.class, () -> manager.checkQuota(identity));
        assertEquals(ERR_AI_GATEWAY_QUOTA_EXCEEDED.getErrorCode(), ex.getErrorCode());

        manager.setWindowMs(1000L);
        manager.checkQuota(identity);
    }

    @Test
    void record_withPricing_writesCostCredit_handComputed() {
        // plan 2683 Phase 2 手算钉公式（cost-model-probe 无 slot，倍率恒 1.0，与运行时刻无关）：
        // (500×10.0 + 250×20.0)/1000 × 1.0 × 1_000_000 = 10_000_000（fixture 见 gateway 测试 VFS）
        // plan 2689 B1：显式 on 底座（写列断言以 enabled 为前置守卫）
        setCostEnabled(true);
        IGatewayContext ctx = contextWithPrincipal("uc1", "hash-uc1", null);
        manager.record(ctx, "cost-test", "acct-a", "cost-model-probe", 500, 250, 750);
        NopAiUsageAggregate row = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean()).get(0);
        assertEquals(10_000_000L, row.getCostCredit(), "手算期望值：单价×tokens/1000×scale");
        assertEquals(750L, row.getTotalTokens(), "token 计量不变（零回归面）");
    }

    @Test
    void record_withoutPricing_costCreditNull_zeroRegression() {
        // 零回归钉子：provider 未命中价格表（cost-off 不在 fixture）→ costCredit=null 不写列
        IGatewayContext ctx = contextWithPrincipal("uc2", "hash-uc2", null);
        manager.record(ctx, "cost-off", "acct-a", "m1", 10, 5, 15);
        NopAiUsageAggregate row = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean()).get(0);
        assertNull(row.getCostCredit(), "缺表直通：无定价视图 = 列保持 null");
        assertEquals(15L, row.getTotalTokens());
        assertEquals(1L, row.getRequestCount());
    }

    @Test
    void record_upsertIncrement_accumulatesCostCredit() {
        // UPSERT 增量分支累加语义：同键两次定价命中 → credit 累加
        // plan 2689 B1：显式 on 底座
        setCostEnabled(true);
        IGatewayContext ctx = contextWithPrincipal("uc3", "hash-uc3", null);
        manager.record(ctx, "cost-test", "acct-a", "cost-model-probe", 500, 250, 750);
        manager.record(ctx, "cost-test", "acct-a", "cost-model-probe", 500, 250, 750);
        NopAiUsageAggregate row = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean()).get(0);
        assertEquals(2L, row.getRequestCount());
        assertEquals(20_000_000L, row.getCostCredit(), "增量分支 credit 累加（10M × 2）");
    }

    @Test
    void record_mixedPricedAndUnpriced_keepsPriorCredit() {
        // 增量分支：先定价命中再缺表直通 → 既有 credit 保持不被抹（null 不覆盖）
        // plan 2689 B1：显式 on 底座
        setCostEnabled(true);
        IGatewayContext ctx = contextWithPrincipal("uc4", "hash-uc4", null);
        manager.record(ctx, "cost-test", "acct-a", "cost-model-probe", 500, 250, 750);
        manager.record(ctx, "cost-off", "acct-a", "cost-model-probe", 100, 100, 200);
        NopAiUsageAggregate row = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean()).get(0);
        assertEquals(10_000_000L, row.getCostCredit(), "无定价请求不抹既有折算值");
        assertEquals(950L, row.getTotalTokens());
    }


    // ===== plan 2683 Phase 2：credit 折算单点函数（CostCalculator）公式钉 =====
    // 期望值全部独立手算（防错公式自洽）；本类已管理 CoreInitialization 生命周期，
    // 折算经 VFS 定价 fixture（gateway 测试资源 _vfs/nop/ai/pricing/_default.pricing.xml）
    // 就在此验证（独立 TestCostCalculator 类曾因同 fork init/destroy 循环引发
    // orm-interceptor-cache 连锁重复注册，收敛到本类，见 daily log）。

    @Test
    void costCalc_handComputed_per1kToken_formula() {
        // (500×10.0 + 250×20.0)/1000 × 1.0 × 1_000_000 = 10_000_000
        //（cost-model-probe 无 slot → 倍率恒 1.0，期望值与运行时刻无关）
        assertEquals(10_000_000L, io.nop.ai.gateway.cost.CostCalculator.computeCostCredit(
                "cost-test", "cost-model-probe", 500, 250));
        // (1×10 + 1×20)/1000 × 1e6 = 30_000
        assertEquals(30_000L, io.nop.ai.gateway.cost.CostCalculator.computeCostCredit(
                "cost-test", "cost-model-probe", 1, 1));
    }

    @Test
    void costCalc_missingPricing_isNull_directPass() {
        assertNull(io.nop.ai.gateway.cost.CostCalculator.computeCostCredit(
                "no-such-provider", "any-model", 100, 100));
        assertNull(io.nop.ai.gateway.cost.CostCalculator.computeCostCredit(null, null, 100, 100));
    }

    @Test
    void costCalc_negativeTokens_clampedToZero_adjudicated() {
        // 负 tokens 钳位 0（显式裁定，不打断记账路径）：(0×10 + 250×20)/1000 × 1e6 = 5_000_000
        assertEquals(5_000_000L, io.nop.ai.gateway.cost.CostCalculator.computeCostCredit(
                "cost-test", "cost-model-probe", -500, 250));
    }

    @Test
    void costCalc_scaleConfig_overrides_creditSize() {
        // scale 键生效：(500×10 + 250×20)/1000 × 1.0 × 100 = 1_000；用后恢复缺省
        AppConfig.getConfigProvider().assignConfigValue(
                "nop.ai.gateway.cost.currency-credit-scale", 100L);
        try {
            assertEquals(1_000L, io.nop.ai.gateway.cost.CostCalculator.computeCostCredit(
                    "cost-test", "cost-model-probe", 500, 250));
        } finally {
            AppConfig.getConfigProvider().assignConfigValue(
                    "nop.ai.gateway.cost.currency-credit-scale", 1_000_000L);
        }
    }

    @Test
    void costCalc_invalidTimezone_fallsBackToSystem() {
        // 非法时区回退系统时区（model-probe 无 slot，倍率与时区无关 → 确定性）
        AppConfig.getConfigProvider().assignConfigValue(
                "nop.ai.gateway.cost.timezone", "Not/AZone");
        try {
            assertEquals(10_000_000L, io.nop.ai.gateway.cost.CostCalculator.computeCostCredit(
                    "cost-test", "cost-model-probe", 500, 250));
        } finally {
            AppConfig.getConfigProvider().assignConfigValue(
                    "nop.ai.gateway.cost.timezone", null);
        }
    }

    @Test
    void costCalc_nonStandardPriceUnit_treatedAsPer1kToken() {
        // priceUnit 非 1k-token 形态按每千 token 处理（WARN 可观测，不拒绝）：
        // (500×2 + 250×4)/1000 × 倍率(0.5|1.0) × 1e6 = 1_000_000 或 2_000_000
        Long credit = io.nop.ai.gateway.cost.CostCalculator.computeCostCredit(
                "cost-test", "not-a-probe-model", 500, 250);
        assertNotNull(credit);
        assertTrue(credit == 2_000_000L || credit == 1_000_000L,
                "slot 倍率 0.5/1.0 两种合法取值，got " + credit);
    }


    // ===== plan 2684 C3：record → recordCredit 钱包接线（同步双写裁定）=====

    private static void setCostEnabled(boolean on) {
        // plan 2689 C8 B1 Fix：record 入账链路以 enabled 为前置守卫（off → costCredit=null
        // 不写列不入钱包）——依赖入账的用例显式 on 底座；键名经 CostConfigs 引用防漂移
        AppConfig.getConfigProvider().assignConfigValue(
                io.nop.ai.gateway.cost.CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), on);
    }

    @Test
    void record_pricingHit_recordsWalletDayAndMonth() {
        // 接线验证（plan Exit Criteria）：costCredit 非 null → day+month 钱包行落库 +
        // 内存计数（手算 10_000_000，与聚合行 costCredit 同源同口径）
        // plan 2689 B1：显式 on 底座（record 入账以 enabled 为前置守卫）
        setCostEnabled(true);
        io.nop.ai.gateway.wallet.QuotaWalletManager walletManager =
                new io.nop.ai.gateway.wallet.QuotaWalletManager();
        walletManager.setDaoProvider(daoProvider);
        walletManager.setOrmTemplate(orm);
        manager.setQuotaWalletManager(walletManager);

        IGatewayContext ctx = contextWithPrincipal("uw1", "hash-uw1", null);
        manager.record(ctx, "cost-test", "acct-a", "cost-model-probe", 500, 250, 750);

        // 钱包 DB 行：day + month 两个周期各一行
        IEntityDao<NopAiQuotaWallet> walletDao =
                daoProvider.daoFor(NopAiQuotaWallet.class);
        List<NopAiQuotaWallet> walletRows = walletDao.findAllByQuery(new io.nop.api.core.beans.query.QueryBean());
        assertEquals(2, walletRows.size(), "day+month 各一条钱包行（fixed 不折算不入账）");
        for (NopAiQuotaWallet row : walletRows) {
            assertEquals(10_000_000L, row.getCreditUsed(), "钱包 creditUsed = 单笔折算 credit");
            assertNull(row.getCreditLimit(), "creditLimit 不由记账写");
        }
        // 内存计数（以当前实际周期键查询）
        String dayStart = walletManager.periodStartOf("uw1", "day");
        String monthStart = walletManager.periodStartOf("uw1", "month");
        assertEquals(10_000_000L, walletManager.creditUsedOf("uw1", "day", dayStart));
        assertEquals(10_000_000L, walletManager.creditUsedOf("uw1", "month", monthStart));
    }

    @Test
    void record_costDisabled_pricingPresent_writesNullCostCredit_noWalletRows() {
        // plan 2689 C8 B1 Fix off 变体零回归钉（M1 B/C 底座断言）：enabled=false + 有价格表
        // + 钱包装配 → costCredit 局部 null：聚合行不写列、钱包零行（D10 全链直通逐位）
        io.nop.ai.gateway.wallet.QuotaWalletManager walletManager =
                new io.nop.ai.gateway.wallet.QuotaWalletManager();
        walletManager.setDaoProvider(daoProvider);
        walletManager.setOrmTemplate(orm);
        manager.setQuotaWalletManager(walletManager);

        IGatewayContext ctx = contextWithPrincipal("uw1-off", "hash-uw1-off", null);
        manager.record(ctx, "cost-test", "acct-a", "cost-model-probe", 500, 250, 750);

        IEntityDao<NopAiQuotaWallet> walletDao = daoProvider.daoFor(NopAiQuotaWallet.class);
        assertTrue(walletDao.findAllByQuery(new io.nop.api.core.beans.query.QueryBean()).isEmpty(),
                "off：钱包不入账（B1 Fix）");
        List<NopAiUsageAggregate> rows = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean());
        assertEquals(1, rows.size());
        assertNull(rows.get(0).getCostCredit(), "off：costCredit 不写列（有价格表也不折算）");
        assertEquals(750L, rows.get(0).getTotalTokens(), "token 计量照常");
    }

    @Test
    void record_withoutPricing_noWalletRows_zeroRegression() {
        // 零回归钉子：costCredit null（缺表直通）→ 不入钱包账，钱包表零行，
        // 既有聚合记账行为与 C2 状态逐位一致
        io.nop.ai.gateway.wallet.QuotaWalletManager walletManager =
                new io.nop.ai.gateway.wallet.QuotaWalletManager();
        walletManager.setDaoProvider(daoProvider);
        walletManager.setOrmTemplate(orm);
        manager.setQuotaWalletManager(walletManager);

        IGatewayContext ctx = contextWithPrincipal("uw2", "hash-uw2", null);
        manager.record(ctx, "cost-off", "acct-a", "m1", 10, 5, 15);

        IEntityDao<NopAiQuotaWallet> walletDao =
                daoProvider.daoFor(NopAiQuotaWallet.class);
        assertTrue(walletDao.findAllByQuery(new io.nop.api.core.beans.query.QueryBean()).isEmpty(),
                "缺表直通：无钱包行");
        List<NopAiUsageAggregate> rows = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean());
        assertEquals(1, rows.size());
        assertNull(rows.get(0).getCostCredit());
        assertEquals(15L, rows.get(0).getTotalTokens(), "token 计量不变（C2 现状）");
    }

    @Test
    void record_walletNotWired_directPass() {
        // null-safe 直通钉子：quotaWalletManager 未装配（精简 classpath/旧部署）→
        // 定价命中也不入钱包账，聚合行为不变（与 credentialResolver 同款 null-safe）
        // plan 2689 B1：显式 on 底座（写列断言以 enabled 为前置）
        setCostEnabled(true);
        IGatewayContext ctx = contextWithPrincipal("uw3", "hash-uw3", null);
        manager.record(ctx, "cost-test", "acct-a", "cost-model-probe", 500, 250, 750);
        IEntityDao<NopAiQuotaWallet> walletDao =
                daoProvider.daoFor(NopAiQuotaWallet.class);
        assertTrue(walletDao.findAllByQuery(new io.nop.api.core.beans.query.QueryBean()).isEmpty(),
                "未装配钱包管理器 = 钱包路径零改动");
        List<NopAiUsageAggregate> rows = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean());
        assertEquals(1, rows.size());
        assertEquals(10_000_000L, rows.get(0).getCostCredit(), "聚合 costCredit 照常写列");
    }

    @Test
    void extractUsageTotals_wireShape_andMissing() {
        long[] totals = UsageQuotaManager.extractUsageTotals(
                java.util.Map.of("usage", java.util.Map.of(
                        "prompt_tokens", 12, "completion_tokens", 3, "total_tokens", 15)));
        assertNotNull(totals);
        assertEquals(12L, totals[UsageQuotaManager.IDX_PROMPT]);
        assertEquals(3L, totals[UsageQuotaManager.IDX_COMPLETION]);
        assertEquals(15L, totals[UsageQuotaManager.IDX_TOTAL]);

        assertNull(UsageQuotaManager.extractUsageTotals(java.util.Map.of("choices", List.of())));
        assertNull(UsageQuotaManager.extractUsageTotals("not-a-map"));
    }

    @Test
    void captureStreamUsage_stashesTerminalFrame() {
        IGatewayContext ctx = new io.nop.gateway.core.context.GatewayContextImpl();
        UsageQuotaManager.captureStreamUsage(ctx, java.util.Map.of(
                "choices", List.of(), "usage", java.util.Map.of("total_tokens", 7)));
        Object stash = ctx.getAttribute(UsageQuotaManager.ATTR_STREAM_USAGE_TOTALS);
        assertTrue(stash instanceof long[]);
        assertEquals(7L, ((long[]) stash)[UsageQuotaManager.IDX_TOTAL]);
    }

    @Test
    void wireResponse_quotaErrorShape_e27Contract() {
        // E-2.7 断言形态（单元级）：专用码经 mapper 专用分支 → 429 + insufficient_quota wire
        NopException quotaError = new NopException(ERR_AI_GATEWAY_QUOTA_EXCEEDED);
        ApiResponse<?> wire = new io.nop.ai.gateway.error.OpenAiGatewayErrorResponseMapper()
                .mapErrorResponse(null, quotaError, null, null);
        assertEquals(429, wire.getHttpStatus());
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> error = (java.util.Map<String, Object>)
                ((java.util.Map<?, ?>) wire.getData()).get("error");
        assertEquals("insufficient_quota", error.get("type"));
        assertEquals("insufficient_quota", error.get("code"));
    }

    private static GatewayTokenIdentity identityOf(IGatewayContext ctx) {
        Object principal = ctx.getAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL);
        return principal instanceof GatewayTokenIdentity ? (GatewayTokenIdentity) principal : null;
    }

    /** ib junit-fork worker JVM 可能已由前序测试类注册 orm-interceptor-cache（GlobalCacheRegistry
     * 全局注册表不在 factoryBean.destroy 之外自动清理）——防御性清掉同名注册，避免
     * duplicate-registration 误报（测试基础设施处理，非产品行为）。 */
    @SuppressWarnings("unchecked")
    private static void clearStaleOrmCache() {
        try {
            java.lang.reflect.Field field = io.nop.commons.cache.GlobalCacheRegistry.class
                    .getDeclaredField("caches");
            field.setAccessible(true);
            ((java.util.Map<String, ?>) field.get(io.nop.commons.cache.GlobalCacheRegistry.instance()))
                    .remove("orm-interceptor-cache");
        } catch (Exception e) {
            // best-effort；正常单类 fork 无残留
        }
    }

}
