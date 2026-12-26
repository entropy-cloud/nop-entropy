package io.nop.ai.gateway.failover;

import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.ai.dao.entity.NopAiQuotaWallet;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.ioc.IBeanProvider;
import io.nop.ai.gateway.cost.CostConfigs;
import io.nop.ai.gateway.cost.CostMetricsImpl;
import io.nop.ai.gateway.cost.ICostMetrics;
import io.nop.ai.gateway.routing.IUserModelEntitlement;
import io.nop.ai.gateway.routing.ModelClassRouter;
import io.nop.ai.gateway.wallet.QuotaWalletManager;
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
import io.nop.gateway.core.context.GatewayContextImpl;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.orm.IOrmSessionFactory;
import io.nop.orm.IOrmTemplate;
import io.nop.orm.dao.OrmDaoProvider;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.factory.DefaultOrmColumnBinderEnhancer;
import io.nop.orm.factory.OrmSessionFactoryBean;
import io.nop.orm.impl.OrmTemplateImpl;
import io.nop.orm.model.IEntityModel;
import io.nop.ai.api.chat.ChatOptions;
import io.nop.ai.api.chat.ChatRequest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_CREDIT_EXCEEDED;
import static io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_QUOTA_EXCEEDED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2685 C4 Phase 2（rule #25）：precheck 钱包闸串联——插入点 = entitlement.filter
 * 之后（review F3）；D4 双闸顺序（token 闸先于钱包闸）；rejected.total 单点计数
 * （review F8，reason=quota|credit）；四类零回归直通钉（无钱包行/limit null/无价格表/
 * enabled=false）。
 */
public class TestPrecheckWalletGatePlan2685 {

    private SimpleDataSource dataSource;
    private OrmSessionFactoryBean factoryBean;
    private IDaoProvider daoProvider;
    private IOrmTemplate orm;
    private QuotaWalletManager walletManager;
    private AiGatewayFailoverInterceptor interceptor;
    private SimpleMeterRegistry meterRegistry;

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
        dataSource.setUrl("jdbc:h2:mem:wallet-gate-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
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
        factoryBean.setGlobalCache(new LocalCacheProvider("wallet-gate", CacheConfig.newConfig(100)));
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

        walletManager = new QuotaWalletManager();
        walletManager.setDaoProvider(daoProvider);
        walletManager.setOrmTemplate(orm);

        meterRegistry = new SimpleMeterRegistry();
        interceptor = new AiGatewayFailoverInterceptor();
        interceptor.setQuotaWalletManager(walletManager);
        interceptor.setCostMetrics(new CostMetricsImpl(meterRegistry));
        // entitlement stub 注入 cost-test 定价候选（路由 fixture 无 cost-test——
        // precheck 闸消费 entitlement.filter 之后形态，review F3；漏配时
        // gateCandidates 为空 → est null → 闸直通，即首跑缺陷根因）
        interceptor.setEntitlement((u, candidates) -> List.of(
                new ModelClassCandidate("cost-test", "cost-model-probe", null, null, null)));
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), true);
    }

    @AfterEach
    void tearDown() {
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), false);
        if (factoryBean != null) {
            factoryBean.destroy();
        }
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

    private IEntityDao<NopAiQuotaWallet> walletDao() {
        return daoProvider.daoFor(NopAiQuotaWallet.class);
    }

    private void seedWallet(String userId, String periodType, String periodStart, Long creditLimit) {
        NopAiQuotaWallet row = walletDao().newEntity();
        row.setId("wg-" + userId + "-" + periodType + "-" + periodStart);
        row.setUserId(userId);
        row.setPeriodType(periodType);
        row.setPeriodStart(periodStart);
        row.setCreditLimit(creditLimit);
        row.setCreditUsed(0L);
        row.setVersion(1);
        java.sql.Timestamp now = new java.sql.Timestamp(System.currentTimeMillis());
        row.setCreateTime(now);
        row.setUpdateTime(now);
        walletDao().saveEntity(row);
    }

    private IGatewayContext contextWith(String userId, String tokenHash, Long quotaLimit) {
        ApiRequest<Object> request = new ApiRequest<>();
        Map<String, Object> data = new LinkedHashMap<>();
        // messages 40 字符 → estIn=ceil(~60/4)=15 tokens（envelope 偏差由粗判兜底）
        data.put("model", "tier-cost");
        data.put("messages", List.of(Map.of("role", "user", "content", "x".repeat(40))));
        request.setData(data);
        GatewayContextImpl ctx = new GatewayContextImpl();
        ctx.setRequest(request);
        ctx.setRequestPath("/v1/chat/completions");
        ctx.setAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL,
                new GatewayTokenIdentity(userId, List.of(), null, null, quotaLimit, tokenHash));
        return ctx;
    }

    private ModelClassRouter router() {
        // tier-cost 模型类候选经 entitlement stub 强制为 cost-test/cost-model-probe
        //（路由 fixture 无 cost-test，故 stub 直返授权候选集，模拟 entitlement.filter 后形态）
        // model-class fixture 无 tier-cost → inClassCandidates 空；候选集由 entitlement
        // stub 注入 cost-test 候选（precheck 使用 entitlement.filter 之后形态，review F3）
        return new ModelClassRouter(new ChatRequest(), new ChatOptions(), null, null, null);
    }

    @Test
    void walletGate_overLimit_throws429CreditExceeded_withRejectedMetric() {
        seedWallet("wg1", "day", walletManager.periodStartOf("wg1", "day"), 5_000_000L);
        // est = probe(10/20)：estIn ~ (60+?)… 手算基见 TestCostEstimatePlan2685；
        // messages 40 字符序列化 ~60+ → estIn ≥ 16 → est = (16×10+1024×20)/1000×1e6 ≥ 20.6M > 5M
        NopException ex = assertThrows(NopException.class,
                () -> interceptor.precheckMultiUserAccess(contextWith("wg1", "hash-wg1", null), router()));
        assertEquals(ERR_AI_GATEWAY_CREDIT_EXCEEDED.getErrorCode(), ex.getErrorCode(),
                "钱包闸专用码（429，insufficient_quota wire 复用）");
        assertEquals(429, ex.getStatus());
        // rejected.total 单点计数（reason=credit）
        assertEquals(1.0, meterRegistry.counter("nop.ai.gateway.cost.rejected.total",
                        "user", "wg1", "reason", "credit").count(),
                "判定超限 → 抛错前同分支打点");
    }

    @Test
    void walletGate_underLimit_passes_zeroAttempt() {
        seedWallet("wg2", "day", walletManager.periodStartOf("wg2", "day"), 999_999_999_999L);
        // 不抛错 = 直通（快路径零 attempt 消费形态——真实 attempt 计数在 attempt 循环，此处不触达）
        interceptor.precheckMultiUserAccess(contextWith("wg2", "hash-wg2", null), router());
        assertEquals(0.0, meterRegistry.counter("nop.ai.gateway.cost.rejected.total",
                "user", "wg2", "reason", "credit").count());
    }

    @Test
    void gateOrder_quotaGateBeforeWalletGate_d4() {
        // D4 双闸顺序：token 闸与钱包闸同时超限 → 先抛 quota-exceeded（token 闸先行）
        seedWallet("wg3", "day", walletManager.periodStartOf("wg3", "day"), 1L);
        // identity quotaLimit=1 且窗口计数器从 0 起 → 0 >= 1 false；需真实超限：
        // 先 record 注入窗口用量 1
        io.nop.ai.gateway.usage.UsageQuotaManager usageManager =
                new io.nop.ai.gateway.usage.UsageQuotaManager();
        usageManager.setDaoProvider(daoProvider);
        usageManager.setOrmTemplate(orm);
        interceptor.setUsageQuotaManager(usageManager);

        IGatewayContext ctx = contextWith("wg3", "hash-wg3", 1L);
        usageManager.record(ctx, "cost-off", "acct", "m", 0, 0, 1L); // 推窗到 limit
        NopException ex = assertThrows(NopException.class,
                () -> interceptor.precheckMultiUserAccess(ctx, router()));
        assertEquals(ERR_AI_GATEWAY_QUOTA_EXCEEDED.getErrorCode(), ex.getErrorCode(),
                "双闸顺序 D4：token 闸先于钱包闸");
        assertEquals(1.0, meterRegistry.counter("nop.ai.gateway.cost.rejected.total",
                "user", "wg3", "reason", "quota").count(), "reason=quota 不双计");
    }

    @Test
    void zeroRegressionNails_disabledOrUnpriced_directPass() {
        // 钉 1：enabled=false（缺省态）→ 闸不拦 + 无 cost meter（r2 Major）
        seedWallet("wg4", "day", walletManager.periodStartOf("wg4", "day"), 1L);
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), false);
        interceptor.precheckMultiUserAccess(contextWith("wg4", "hash-wg4", null), router());
        assertTrue(meterRegistry.getMeters().isEmpty(),
                "enabled=false：registry 无任何 cost meter");
        // 恢复 enabled（@AfterEach 也会兜底恢复）
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), true);

        // 钉 2：无钱包行 → 直通
        interceptor.precheckMultiUserAccess(contextWith("wg5", "hash-wg5", null), router());

        // 钉 3：候选缺价格表 → 直通（entitlement stub 返回未定价候选）
        interceptor.setEntitlement((u, candidates) -> List.of(
                new ModelClassCandidate("no-such-provider", "m", null, null, null)));
        seedWallet("wg5", "day", walletManager.periodStartOf("wg5", "day"), 1L);
        interceptor.precheckMultiUserAccess(contextWith("wg5", "hash-wg5", null), router());

        // 钉 4：钱包管理器未装配 → 直通（null-safe）
        interceptor.setQuotaWalletManager(null);
        interceptor.setEntitlement(null);
        seedWallet("wg6", "day", walletManager.periodStartOf("wg6", "day"), 1L);
        interceptor.precheckMultiUserAccess(contextWith("wg6", "hash-wg6", null), router());
    }

    @Test
    void rejectedMetric_otherErrorCodes_notCounted() {
        // 403 entitlement 等其它码原样重抛不计数（review F8：单点覆盖双闸，不误计）
        interceptor.setEntitlement((u, candidates) -> List.of());
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), true);
        NopException ex = assertThrows(NopException.class,
                () -> interceptor.precheckMultiUserAccess(contextWith("wg7", "hash-wg7", null), router()));
        assertEquals(io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_ENTITLEMENT_EMPTY.getErrorCode(),
                ex.getErrorCode(), "entitlement 空候选 403 原样重抛");
        assertEquals(0, meterRegistry.getMeters().size(), "非双闸码不计数");
    }
}
