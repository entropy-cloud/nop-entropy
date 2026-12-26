package io.nop.ai.service.entity;

import io.nop.ai.dao.entity.NopAiGatewayToken;
import io.nop.ai.dao.entity.NopAiUsageAggregate;
import io.nop.ai.dao.util.GatewayTokenHashes;
import io.nop.api.core.ioc.IBeanProvider;
import io.nop.commons.cache.CacheConfig;
import io.nop.commons.cache.LocalCacheProvider;
import io.nop.core.CoreConstants;
import io.nop.core.context.IServiceContext;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.api.IDaoProvider;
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
import io.nop.dao.api.IEntityDao;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.Map;

import static io.nop.ai.service.NopAiErrors.ERR_AI_TOKEN_GENERATE_USER_REQUIRED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2675 WI7 Phase 3（rule #25）：管理面 BizModel 单测（真实 ORM 栈 + H2）。
 * 覆盖：生成方法（明文不落库、hash 与 GatewayTokenHashes 同算法一致、两次生成不同 key、
 * 归属用户取上下文身份、无身份显式拒绝 rule #24）；报表汇总查询（过滤集求和）。
 */
public class TestNopAiGatewayTokenGenerateAndReport {

    private SimpleDataSource dataSource;
    private IJdbcTemplate jdbcTemplate;
    private OrmSessionFactoryBean factoryBean;
    private IOrmTemplate orm;
    private IDaoProvider daoProvider;
    private NopAiGatewayTokenBizModel tokenBiz;
    private NopAiUsageAggregateBizModel usageBiz;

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
        dataSource.setUrl("jdbc:h2:mem:token-gen-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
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
        factoryBean.setGlobalCache(new LocalCacheProvider("token-gen", CacheConfig.newConfig(100)));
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
        jdbcTemplate.executeMultiSql(new SQL(createSql));

        tokenBiz = new NopAiGatewayTokenBizModel();
        tokenBiz.setDaoProvider(daoProvider);
        tokenBiz.setOrmTemplate(orm);
        usageBiz = new NopAiUsageAggregateBizModel();
        usageBiz.setDaoProvider(daoProvider);
    }

    @AfterEach
    void tearDown() {
        if (factoryBean != null) {
            factoryBean.destroy();
        }
    }

    private static IServiceContext contextWithUser(String userId) {
        return new io.nop.core.context.ServiceContextImpl() {
            @Override
            public String getUserId() {
                return userId;
            }
        };
    }

    private IEntityDao<NopAiGatewayToken> tokenDao() {
        return daoProvider.daoFor(NopAiGatewayToken.class);
    }

    @Test
    void generateToken_plaintextReturnedOnce_hashStored_noPlaintextInDb() {
        Map<String, Object> result = tokenBiz.generateToken("big-model", 1000L, null,
                contextWithUser("admin-u"));

        String plaintext = (String) result.get("token");
        assertNotNull(plaintext);
        assertTrue(plaintext.startsWith("sk-"), "one-api 惯例前缀");
        assertEquals(67, plaintext.length(), "sk- + 64 hex chars");

        String expectedHash = GatewayTokenHashes.sha256Hex(plaintext);
        assertEquals(expectedHash, result.get("tokenHash"), "生成 key 必须能过 auth 校验（同算法）");

        // 明文不落库：库中只有 hash 行
        assertEquals(1, tokenDao().findAllByQuery(new io.nop.api.core.beans.query.QueryBean()).size());
        NopAiGatewayToken stored = tokenDao().findAllByQuery(
                new io.nop.api.core.beans.query.QueryBean()).get(0);
        assertEquals(expectedHash, stored.getTokenHash());
        assertFalse(stored.getTokenHash().contains(plaintext));
        assertEquals("admin-u", stored.getUserId(), "归属用户 = 当前上下文身份");
        assertEquals("big-model", stored.getScope());
        assertEquals(1000L, stored.getQuotaLimit());
        assertTrue(stored.getEnabled());

        // 库值 == hash（两列查询走默认行 mapper；单列会退化为标量列表，WI4 测试先例）
        java.util.List<Map<String, Object>> rows = jdbcTemplate.findAll(SQL.begin()
                .sql("select id, token_hash from nop_ai_gateway_token").end());
        Object storedHash = rows.get(0).get("TOKEN_HASH");
        assertNotNull(storedHash);
        assertEquals(expectedHash, storedHash.toString());
    }

    @Test
    void generateToken_twoCalls_differentKeys() {
        Map<String, Object> r1 = tokenBiz.generateToken(null, null, null, contextWithUser("u1"));
        Map<String, Object> r2 = tokenBiz.generateToken(null, null, null, contextWithUser("u1"));
        assertNotEquals(r1.get("token"), r2.get("token"), "两次生成必得不同 key（随机源）");
        assertNotEquals(r1.get("tokenHash"), r2.get("tokenHash"));
    }

    @Test
    void generateToken_noContextUser_failsLoud_rule24() {
        io.nop.api.core.exceptions.NopException ex = assertThrows(
                io.nop.api.core.exceptions.NopException.class,
                () -> tokenBiz.generateToken(null, null, null, contextWithUser(null)));
        assertEquals(ERR_AI_TOKEN_GENERATE_USER_REQUIRED.getErrorCode(), ex.getErrorCode(),
                "无归属身份显式拒绝，不返回空明文（rule #24）");
    }

    @Test
    void report_sumsFilteredRows() {
        IEntityDao<NopAiUsageAggregate> dao = daoProvider.daoFor(NopAiUsageAggregate.class);
        insertUsage(dao, "u-a", "acct-1", "m1", 1L, 2L, 3L, 1L);
        insertUsage(dao, "u-a", "acct-2", "m2", 10L, 20L, 30L, 2L);
        insertUsage(dao, "u-b", "acct-1", "m1", 100L, 200L, 300L, 3L);

        Map<String, Object> all = usageBiz.report(null, null, null, null, null,
                contextWithUser("admin"));
        assertEquals(3, ((Number) all.get("rowCount")).intValue());
        assertEquals(111, ((Number) all.get("promptTokens")).intValue());
        assertEquals(222, ((Number) all.get("completionTokens")).intValue());
        assertEquals(333, ((Number) all.get("totalTokens")).intValue());
        assertEquals(6, ((Number) all.get("requestCount")).intValue());

        Map<String, Object> filtered = usageBiz.report("u-a", null, null, null, null,
                contextWithUser("admin"));
        assertEquals(2, ((Number) filtered.get("rowCount")).intValue());
        assertEquals(33, ((Number) filtered.get("totalTokens")).intValue());

        Map<String, Object> byModel = usageBiz.report(null, null, "m1", null, null,
                contextWithUser("admin"));
        assertEquals(101, ((Number) byModel.get("promptTokens")).intValue());
    }

    private static void insertUsage(IEntityDao<NopAiUsageAggregate> dao, String userId, String accountKey,
                                    String model, long prompt, long completion, long total, long requests) {
        NopAiUsageAggregate row = dao.newEntity();
        row.setId("usage-" + userId + "-" + accountKey + "-" + model + "-" + System.nanoTime());
        row.setUserId(userId);
        row.setAccountKey(accountKey);
        row.setModel(model);
        row.setWindowStart(new java.sql.Timestamp(System.currentTimeMillis()));
        row.setPromptTokens(prompt);
        row.setCompletionTokens(completion);
        row.setTotalTokens(total);
        row.setRequestCount(requests);
        row.setVersion(1);
        dao.saveEntity(row);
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
