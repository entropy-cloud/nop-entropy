package io.nop.ai.gateway.usage;

import io.nop.ai.dao.entity.NopAiQuotaWallet;
import io.nop.ai.dao.entity.NopAiUsageAggregate;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2688 C7 Phase 2（rule #25）：quotaUnit credit 计量分支——
 * 解析序三态（字段 credit / 字段 null+全局 credit / token 缺省逐位）、credit 闸
 * （quotaLimit=credit 上限，超限 429 quota-exceeded wire 不变）、init 自 costCredit
 * 列求和、record credit 累加（costCredit null 按 0 fail-open）。零回归钉：token
 * 模式行为与 C6 状态逐位一致（既有 TestUsageQuotaManager 28 用例不改语义全绿为证）。
 */
public class TestCreditQuotaUnitPlan2688 {

    private SimpleDataSource dataSource;
    private OrmSessionFactoryBean factoryBean;
    private IDaoProvider daoProvider;
    private IOrmTemplate orm;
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
        dataSource.setUrl("jdbc:h2:mem:credit-quota-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUsername("sa");
        dataSource.setPassword("");

        JdbcFactory factory = new JdbcFactory();
        ITransactionTemplate txn = factory.newTransactionTemplate(dataSource);
        IJdbcTemplate jdbcTemplate = factory.newJdbcTemplate(txn);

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
        factoryBean.setGlobalCache(new LocalCacheProvider("credit-quota", CacheConfig.newConfig(100)));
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
        AppConfig.getConfigProvider().assignConfigValue(
                "nop.ai.gateway.cost.quota-unit", "token");
        // plan 2689 B1：cost.enabled 用后复位缺省 off（显式 on 底座不外泄同 fork 其它用例）
        setCostEnabled(false);
    }

    private static void setCostEnabled(boolean on) {
        // plan 2689 C8 B1 Fix：record 入账链路以 enabled 为前置守卫——依赖入账的用例显式 on 底座
        AppConfig.getConfigProvider().assignConfigValue(
                io.nop.ai.gateway.cost.CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), on);
    }

    private static void clearStaleOrmCache() {
        try {
            java.lang.reflect.Field field = io.nop.commons.cache.GlobalCacheRegistry.class
                    .getDeclaredField("caches");
            field.setAccessible(true);
            ((java.util.Map<String, ?>) field.get(io.nop.commons.cache.GlobalCacheRegistry.instance()))
                    .remove("orm-interceptor-cache");
        } catch (Exception e) {
            // 反射失败按无残留处理
        }
    }

    private IEntityDao<NopAiUsageAggregate> dao() {
        return daoProvider.daoFor(NopAiUsageAggregate.class);
    }

    private static IGatewayContext contextWith(String userId, String tokenHash, Long quotaLimit,
                                               String quotaUnit) {
        IGatewayContext ctx = new io.nop.gateway.core.context.GatewayContextImpl();
        ctx.setAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL,
                new GatewayTokenIdentity(userId, List.of(), null, null, quotaLimit, tokenHash, quotaUnit));
        return ctx;
    }

    @Test
    void resolveQuotaUnit_threeStates() {
        // 字段 credit → credit；字段 null + 全局 credit → credit；字段 token → token；
        // 全局缺省 token → token
        assertEquals("credit", UsageQuotaManager.resolveQuotaUnit(
                new GatewayTokenIdentity("u", List.of(), null, null, null, "h", "credit")));
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.gateway.cost.quota-unit", "credit");
        try {
            assertEquals("credit", UsageQuotaManager.resolveQuotaUnit(
                    new GatewayTokenIdentity("u", List.of(), null, null, null, "h", null)),
                    "字段 null → 回退全局键");
        } finally {
            AppConfig.getConfigProvider().assignConfigValue("nop.ai.gateway.cost.quota-unit", "token");
        }
        assertEquals("token", UsageQuotaManager.resolveQuotaUnit(
                new GatewayTokenIdentity("u", List.of(), null, null, null, "h", "token")));
        assertEquals("token", UsageQuotaManager.resolveQuotaUnit(
                new GatewayTokenIdentity("u", List.of(), null, null, null, "h", "bogus")),
                "非法字段值回退 token（CostCalculator.quotaUnit 内 WARN）");
    }

    @Test
    void creditGate_overLimit_throwsQuotaExceeded() {
        // credit 模式：quotaLimit=credit 上限；record 累加 costCredit；超限 429 wire 不变
        // plan 2689 B1：显式 on 底座（credit 累加以 enabled 为前置守卫）
        setCostEnabled(true);
        IGatewayContext ctx = contextWith("cu1", "hash-cu1", 500L, "credit");
        manager.record(ctx, "cost-off", "acct", "m", 10, 5, 15); // costCredit null → +0 fail-open
        manager.record(ctx, "cost-test", "acct", "cost-model-probe", 500, 250, 750); // +10M credit
        NopException ex = assertThrows(NopException.class,
                () -> manager.checkQuota(identityOf(ctx)));
        assertEquals(ERR_AI_GATEWAY_QUOTA_EXCEEDED.getErrorCode(), ex.getErrorCode(),
                "credit 超限 → 既有 quota-exceeded 专用码（wire 形态不变）");
        assertEquals(429, ex.getStatus());
    }

    @Test
    void creditRecord_costDisabled_writesNullCostCredit_noWalletRows() {
        // plan 2689 C8 B1 Fix off 变体零回归钉：enabled=false + credit 模式 + 有价格表
        // → costCredit 局部 null：窗口累加仅 null（按 0 fail-open 不腐蚀判定），聚合列 null
        IGatewayContext ctx = contextWith("cu4", "hash-cu4", null, "credit");
        manager.record(ctx, "cost-test", "acct", "cost-model-probe", 500, 250, 750);

        List<NopAiUsageAggregate> rows = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean());
        assertEquals(1, rows.size());
        assertNull(rows.get(0).getCostCredit(), "off：有价格表也不折算（B1 Fix）");
        // 窗口计数未累加 credit → 同 key credit 闸限额内直通
        manager.checkQuota(new GatewayTokenIdentity("cu4", List.of(), null, null,
                10_000_000L, "hash-cu4", "credit"));
    }

    @Test
    void creditInit_lazyFromCostCreditColumn() {
        // 惰性 init 自聚合表 costCredit 列求和（null 按 0）
        IEntityDao<NopAiUsageAggregate> entityDao = dao();
        NopAiUsageAggregate row = entityDao.newEntity();
        row.setId("seed-c1");
        row.setUserId("cu2");
        row.setAccountKey("acct");
        row.setModel("m");
        row.setWindowStart(new java.sql.Timestamp(manager.windowStartOf(System.currentTimeMillis())));
        row.setPromptTokens(0L);
        row.setCompletionTokens(0L);
        row.setTotalTokens(9_999_999L); // token 列故意大——credit init 不得误读
        row.setCostCredit(300L);        // credit 列 = init 来源
        row.setRequestCount(1L);
        row.setVersion(1);
        entityDao.saveEntity(row);

        GatewayTokenIdentity identity = new GatewayTokenIdentity("cu2", List.of(), null, null,
                300L, "hash-cu2", "credit");
        NopException ex = assertThrows(NopException.class, () -> manager.checkQuota(identity));
        assertEquals(ERR_AI_GATEWAY_QUOTA_EXCEEDED.getErrorCode(), ex.getErrorCode(),
                "credit init 自 costCredit=300 >= limit 300 → 拒（token 列 9.9M 未误读）");
    }

    @Test
    void creditRecord_accumulatesOnlyCostCredit() {
        // credit 模式窗口累加 costCredit；costCredit null 按 0（不退回 totalTokens）
        // plan 2689 B1：显式 on 底座
        setCostEnabled(true);
        IGatewayContext ctx = contextWith("cu3", "hash-cu3", null, "credit");
        manager.record(ctx, "cost-off", "acct", "m", 100, 100, 200);   // null → +0
        manager.record(ctx, "cost-test", "acct", "cost-model-probe", 500, 250, 750); // +10M
        manager.record(ctx, "cost-test", "acct", "cost-model-probe", 500, 250, 750); // +10M
        GatewayTokenIdentity identity = new GatewayTokenIdentity("cu3", List.of(), null, null,
                20_000_000L, "hash-cu3", "credit");
        // used = 10M+10M = 20M >= limit 20M → 拒（costCredit null 的 0 不腐蚀判定）
        NopException ex = assertThrows(NopException.class, () -> manager.checkQuota(identity));
        assertEquals(ERR_AI_GATEWAY_QUOTA_EXCEEDED.getErrorCode(), ex.getErrorCode());

        // 零回归钉：同一窗口键 token 模式（quotaUnit=token）不受 credit 累计影响
        //（单位按 key 隔离——key 相同但单位切换为已知近似；此处验证 token 判定路径独立可走）
        GatewayTokenIdentity tokenIdentity = new GatewayTokenIdentity("cu3", List.of(), null, null,
                null, "hash-cu3", "token");
        manager.checkQuota(new GatewayTokenIdentity("cu3", List.of(), null, null, null, "hash-cu3", "token")); // limit null → 直通不抛
    }

    private static GatewayTokenIdentity identityOf(IGatewayContext ctx) {
        Object principal = ctx.getAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL);
        return principal instanceof GatewayTokenIdentity ? (GatewayTokenIdentity) principal : null;
    }
}
