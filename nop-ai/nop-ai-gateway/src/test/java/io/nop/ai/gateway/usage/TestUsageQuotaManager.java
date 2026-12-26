package io.nop.ai.gateway.usage;

import io.nop.ai.dao.entity.NopAiUsageAggregate;
import io.nop.api.core.beans.ApiResponse;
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
        manager.record(ctx, "acct-a", "m1", 10, 5, 15);
        manager.record(ctx, "acct-a", "m1", 7, 3, 10);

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
        manager.record(ctx, "acct-a", "m1", 1, 1, 2);
        manager.record(ctx, "acct-b", "m1", 2, 2, 4);
        manager.record(ctx, "acct-a", "m2", 3, 3, 6);

        List<NopAiUsageAggregate> rows = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean());
        assertEquals(3, rows.size(), "异键分行（D3 聚合键）");
    }

    @Test
    void record_missingUsage_recordsZeroTokens_plusRequestCount_rule24() {
        // rule #24 显式裁定：usage 缺失按 0 记（请求计数仍 +1），不留 TODO
        IGatewayContext ctx = contextWithPrincipal("u3", "hash-u3", null);
        manager.record(ctx, "acct-a", "m1", 0, 0, 0);
        List<NopAiUsageAggregate> rows = dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean());
        assertEquals(1, rows.size());
        assertEquals(0L, rows.get(0).getTotalTokens());
        assertEquals(1L, rows.get(0).getRequestCount());
    }

    @Test
    void record_noPrincipal_explicitSkip() {
        // 无身份（直通形态）：显式跳记（无归属键），不抛错不产生行
        IGatewayContext ctx = new io.nop.gateway.core.context.GatewayContextImpl();
        manager.record(ctx, "acct-a", "m1", 1, 1, 2);
        assertTrue(dao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean()).isEmpty());
    }

    @Test
    void checkQuota_overLimit_throws429DedicatedCode() {
        IGatewayContext ctx = contextWithPrincipal("u4", "hash-u4", 10L);
        manager.record(ctx, "acct-a", "m1", 4, 6, 10);
        NopException ex = assertThrows(NopException.class,
                () -> manager.checkQuota(identityOf(ctx)));
        assertEquals(ERR_AI_GATEWAY_QUOTA_EXCEEDED.getErrorCode(), ex.getErrorCode(),
                "D2 专用码（mapper 429/insufficient_quota 分支的输入）");
        assertEquals(429, ex.getStatus());
    }

    @Test
    void checkQuota_underLimit_passes() {
        GatewayTokenIdentity identity = new GatewayTokenIdentity("u5", List.of(), null, null, 100L, "hash-u5");
        manager.record(contextWithPrincipal("u5", "hash-u5", 100L), "acct-a", "m1", 1, 1, 2);
        manager.checkQuota(identity);
    }

    @Test
    void checkQuota_nullLimit_passes_zeroRegression() {
        GatewayTokenIdentity identity = new GatewayTokenIdentity("u6", List.of(), null, null, null, "hash-u6");
        manager.record(contextWithPrincipal("u6", "hash-u6", null), "acct-a", "m1", 5, 5, 10);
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
        manager.record(ctx, "acct-a", "m1", 0, 0, 5L);
        NopException ex = assertThrows(NopException.class, () -> manager.checkQuota(identity));
        assertEquals(ERR_AI_GATEWAY_QUOTA_EXCEEDED.getErrorCode(), ex.getErrorCode());

        manager.setWindowMs(1000L);
        manager.checkQuota(identity);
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
