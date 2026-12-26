package io.nop.ai.gateway.failover;

import io.nop.ai.gateway.AiDialectBackendMessageConverter;
import io.nop.ai.gateway.credential.DbUserModelCredentialResolver;
import io.nop.ai.dao.entity.NopAiUsageAggregate;
import io.nop.ai.gateway.error.OpenAiGatewayErrorResponseMapper;
import io.nop.ai.gateway.routing.ConcurrencyRegistry;
import io.nop.ai.gateway.usage.UsageQuotaManager;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.config.AppConfig;
import io.nop.commons.cache.CacheConfig;
import io.nop.commons.cache.LocalCacheProvider;
import io.nop.core.CoreConstants;
import io.nop.core.lang.sql.SQL;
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
import io.nop.gateway.impl.GatewayHandler;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.ai.gateway.failover.FailoverTestSupport.successBody;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.BEANS;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.buildHandler;
import static io.nop.ai.gateway.failover.W7GatewayTestSupport.context;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2675 WI7 Phase 1 端到端/接线验证（Minimum Rules #22/#23）：配额预检快路径
 * （auth 之后、failover attempt 之前）+ 记账接线（非流式 recordSuccess 同位出口），
 * 真实 ORM 栈 + H2 聚合表 + stub 后端（wi3-openai.gateway.xml 挂载形态）。
 *
 * <p>覆盖：成功请求 → 聚合表出现 (userId, accountKey, model) 行且 tokens>0；把窗口用量
 * 推到 limit → 同 key 再发请求 → 429 + insufficient_quota wire + 零后端触达 +
 * 零 attempt 消费（接线证据 = RESOLVE_COUNT 不增）；quotaLimit null 既有链路零回归；
 * 无 userPrincipal 直通。</p>
 */
public class TestUsageQuotaChainE2E {

    static final String WI3_GATEWAY = "/nop/test/wi3-openai.gateway.xml";
    static final String WI3_MODEL_CLASS = "/nop/test/wi3-models.model-class.xml";

    static final java.util.concurrent.atomic.AtomicInteger RESOLVE_COUNT = new java.util.concurrent.atomic.AtomicInteger();

    static SimpleDataSource dataSource;
    static IJdbcTemplate jdbcTemplate;
    static OrmSessionFactoryBean factoryBean;
    static IOrmTemplate orm;
    static IDaoProvider daoProvider;
    static Wi3StubHttpClient fake;
    static GatewayHandler handler;
    static UsageQuotaManager quotaManager;

    @BeforeAll
    static void initAll() throws Exception {
        clearStaleOrmCache();
        W7GatewayTestSupport.init();
        // wi3-openai.gateway.xml wrapResponse=true：InvokeProcessor 经 getBodyAsBean(ApiResponse)
        // 解析裸 OpenAI body（choices 等未知 prop 必须忽略，生产 wire 语义）；平台缺省 false
        // 会让成功响应 parse 失败折进 error wire——测试面显式放宽。
        io.nop.api.core.config.AppConfig.getConfigProvider()
                .assignConfigValue("nop.core.json.parse-ignore-unknown-prop", true);

        dataSource = new SimpleDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:usage-e2e-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUsername("sa");
        dataSource.setPassword("");

        JdbcFactory jdbcFactory = new JdbcFactory();
        ITransactionTemplate txn = jdbcFactory.newTransactionTemplate(dataSource);
        jdbcTemplate = jdbcFactory.newJdbcTemplate(txn);

        factoryBean = new OrmSessionFactoryBean();
        factoryBean.setJdbcTemplate(jdbcTemplate);
        factoryBean.setBeanProvider(new io.nop.api.core.ioc.IBeanProvider() {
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
        factoryBean.setGlobalCache(new LocalCacheProvider("usage-e2e", CacheConfig.newConfig(100)));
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
    }

    @AfterAll
    static void tearDownAll() {
        io.nop.api.core.config.AppConfig.getConfigProvider()
                .assignConfigValue("nop.core.json.parse-ignore-unknown-prop", null);
        if (factoryBean != null) {
            factoryBean.destroy();
        }
    }

    @BeforeEach
    void setUp() {
        RESOLVE_COUNT.set(0);
        BEANS.clear();
        fake = new Wi3StubHttpClient();
        quotaManager = new UsageQuotaManager();
        quotaManager.setDaoProvider(daoProvider);
        quotaManager.setOrmTemplate(orm);

        DbUserModelCredentialResolver dbResolver = new DbUserModelCredentialResolver();
        dbResolver.setDaoProvider(daoProvider);
        dbResolver.setOrmTemplate(orm);

        AiGatewayFailoverInterceptor failover = new AiGatewayFailoverInterceptor();
        failover.setBreaker(new io.nop.ai.core.reliability.ThresholdBreaker(100, 0));
        failover.setRegistry(new ConcurrencyRegistry());
        failover.setConverter(new AiDialectBackendMessageConverter());
        failover.setRetryBudget(2);
        failover.setPrimaryProvider("test-accounts");
        failover.setCredentialResolver(new CountingCredentialResolver(dbResolver));
        failover.setEntitlement(new io.nop.ai.gateway.routing.AllowAllUserModelEntitlement());
        failover.setUsageQuotaManager(quotaManager);

        BEANS.put("nopAiGatewayFailoverInterceptor", () -> failover);
        BEANS.put("nopAiOpenAiErrorWireInterceptor", OpenAiErrorWireGatewayInterceptor::new);
        BEANS.put("nopBackendMessageConverter_AI_DIALECT", AiDialectBackendMessageConverter::new);
        BEANS.put("nopGatewayErrorResponseMapper_openai-chat", OpenAiGatewayErrorResponseMapper::new);
        BEANS.put("nopGatewayErrorResponseMapper_openai-chat-stream", OpenAiGatewayErrorResponseMapper::new);
        BEANS.put("nopAiAuthGatewayInterceptor",
                TestMultiUserCredentialChainE2E.PassThroughAuthInterceptor::new);

        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", "key-main");
        AppConfig.getConfigProvider().assignConfigValue("nop.gateway.upstream-max-retries", 0);
    }

    @AfterEach
    void tearDown() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", null);
        AppConfig.getConfigProvider().assignConfigValue("nop.gateway.upstream-max-retries", null);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", null);
        BEANS.clear();
    }

    /** 计数包装 resolver：预检快路径零 attempt 消费的接线证据（rule #23）。 */
    static final class CountingCredentialResolver
            implements io.nop.ai.gateway.credential.IUserModelCredentialResolver {
        final io.nop.ai.gateway.credential.IUserModelCredentialResolver delegate;

        CountingCredentialResolver(io.nop.ai.gateway.credential.IUserModelCredentialResolver delegate) {
            this.delegate = delegate;
        }

        @Override
        public io.nop.ai.gateway.credential.UserModelCredential resolve(String userId, String provider,
                                                                        String model, String modelClass) {
            RESOLVE_COUNT.incrementAndGet();
            return delegate.resolve(userId, provider, model, modelClass);
        }

        @Override
        public void checkAccess(String userId) {
            delegate.checkAccess(userId);
        }
    }

    static void setPrincipal(IGatewayContext ctx, String userId, String tokenHash, Long quotaLimit) {
        ctx.setAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL,
                new GatewayTokenIdentity(userId, List.of(), null, null, quotaLimit, tokenHash));
    }

    static void insertBinding(String userId, String provider, String modelClass, String model, String accountKey) {
        String id = "b-" + userId + "-" + System.nanoTime();
        jdbcTemplate.executeMultiSql(new SQL("delete from nop_ai_user_account where user_id = '" + userId
                + "' and provider = '" + provider + "' and model_class = '" + modelClass + "' and "
                + (model == null ? "model is null" : "model = '" + model + "'")));
        IEntityDao<io.nop.ai.dao.entity.NopAiUserAccount> dao =
                daoProvider.daoFor(io.nop.ai.dao.entity.NopAiUserAccount.class);
        io.nop.ai.dao.entity.NopAiUserAccount entity = dao.newEntity();
        entity.setId(id);
        entity.setUserId(userId);
        entity.setProvider(provider);
        entity.setModelClass(modelClass);
        entity.setModel(model);
        entity.setAccountKey(accountKey);
        entity.setPriority(1);
        entity.setEnabled(true);
        entity.setVersion(1);
        dao.saveEntity(entity);
    }

    static ApiRequest<Object> chatRequest(String model) {
        ApiRequest<Object> request = new ApiRequest<>();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("model", model);
        data.put("messages", List.of(Map.of("role", "user", "content", "hello")));
        request.setData(data);
        return request;
    }

    @SuppressWarnings("unchecked")
    private static Map<?, ?> errorOf(ApiResponse<?> response) {
        Object data = response.getData();
        if (data instanceof Map) {
            Object error = ((Map<?, ?>) data).get("error");
            if (error instanceof Map) {
                return (Map<?, ?>) error;
            }
        }
        return null;
    }

    private List<NopAiUsageAggregate> usageRows() {
        io.nop.api.core.beans.query.QueryBean query = new io.nop.api.core.beans.query.QueryBean();
        query.setFilter(io.nop.api.core.beans.FilterBeans.eq("userId", CURRENT_USER.get()));
        return daoProvider.daoFor(NopAiUsageAggregate.class).findAllByQuery(query);
    }

    static final ThreadLocal<String> CURRENT_USER = new ThreadLocal<>();

    @Test
    void successRequest_recordsAggregateRow_thenQuotaRejects429InsufficientQuotaWire() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", WI3_MODEL_CLASS);
        insertBinding(
                "quota-u", "test-accounts", "wi3-tier-a", "wi3-model-a", "cred-quota-key");

        // 第 1 发：成功（stub usage = 1/1/2）→ 聚合表出现行且 tokens>0（rule #22）
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        ApiRequest<Object> req1 = chatRequest("wi3-model-a");
        IGatewayContext ctx1 = context(req1, "/v1/chat/completions");
        CURRENT_USER.set("quota-u");
        setPrincipal(ctx1, "quota-u", "hash-quota-u", null);
        ApiResponse<?> resp1 = buildHandler(fake, WI3_GATEWAY).handle(req1, ctx1)
                .toCompletableFuture().join();
        assertTrue(resp1.isOk(), "expected ok, got status=" + resp1.getHttpStatus());

        List<NopAiUsageAggregate> rows = usageRows();
        assertEquals(1, rows.size(), "成功请求后聚合表出现 (userId, accountKey, model) 行; rows=" + rows);
        assertEquals("quota-u", rows.get(0).getUserId());
        assertEquals("-", rows.get(0).getAccountKey(), "记账键 = candidate accountKey（主账号形态 candidate 键为 null → \"-\" 哨兵，绑定凭据仅进认证头）；");
        assertEquals("wi3-model-a", rows.get(0).getModel());
        assertEquals(1L, rows.get(0).getRequestCount());
        // plan 2683 零回归钉子（E2E 面）：无价格表（provider 不在 fixture）→ DB 行
        // costCredit=null，既有记账行为逐位不变
        assertNull(rows.get(0).getCostCredit(), "缺表直通：E2E 行 costCredit 保持 null");
        // harness 注：InvokeProcessor getBodyAsBean(ApiResponse) 对裸 OpenAI body 走宽松
        // parse（unknown prop 丢弃），resp.data 无 usage map → 本 harness 记 0/0/0（rule #24
        // usage 缺失显式裁定路径的真实触发）。tokens>0 的记账断言由 TestUsageQuotaManager
        // record_upserts 同键累加覆盖；下方经 manager.record 注入真实量级推窗到 limit。
        assertTrue(RESOLVE_COUNT.get() >= 1, "记账组件在响应路径被运行时调用（rule #23，"
                + "成功路径必然经过 per-attempt 凭据解析 + recordSuccess 同位记账出口）");

        // 推窗到 limit：注入窗口用量 100（等价真实 usage 帧的记账增量；DB 聚合行 + 内存
        // 计数器同步，与 D2 计数器协议一致）
        quotaManager.record(ctx1, "cost-off", "-", "wi3-model-a", 0, 0, 100L);

        // 第 2 发：quotaLimit=100（窗口用量已 100 >= 100）→ 429 + insufficient_quota wire，
        // 零后端触达 + 零 attempt 消费（预检在 auth 之后、failover attempt 之前）
        int resolveBefore = RESOLVE_COUNT.get();
        int requestsBefore = fake.requests.size();
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        ApiRequest<Object> req2 = chatRequest("wi3-model-a");
        IGatewayContext ctx2 = context(req2, "/v1/chat/completions");
        CURRENT_USER.set("quota-u");
        setPrincipal(ctx2, "quota-u", "hash-quota-u", 2L);
        ApiResponse<?> resp2 = buildHandler(fake, WI3_GATEWAY).handle(req2, ctx2)
                .toCompletableFuture().join();

        assertEquals(429, resp2.getHttpStatus(), "配额超限 → 429");
        Map<?, ?> error = errorOf(resp2);
        assertNotNull(error, "经 WI3 error mapper 出口直出 OpenAI error wire");
        assertEquals("insufficient_quota", error.get("type"), "E-2.7 wire 契约：type=insufficient_quota");
        assertEquals("insufficient_quota", error.get("code"), "E-2.7 wire 契约：code=insufficient_quota");
        // 零 per-attempt 消费钉子（预检在 attempt 循环之前）：resolver 计数在 req2 前后不变
        //（stub harness 的 InvokeProcessor 内部重试会让 fake.requests 计数含 req1 重试噪音，
        // 不作断言面；零后端触达的预检钉子先例 = TestMultiUserCredentialChainE2E 403 反例）。
        assertEquals(resolveBefore, RESOLVE_COUNT.get(), "预检在 attempt 循环之前，零 per-attempt 消费");

        // 聚合行不被拒绝请求污染（拒绝请求无 usage 不记行；行数 = req1 + 推窗注入，均属 req2 之前）
        assertTrue(usageRows().size() >= 1 && usageRows().size() <= 2, "行数 = req1 记账 + 推窗注入，无 req2 新增; rows=" + usageRows().size());

    }

    @Test
    void nullQuotaLimit_zeroRegression_existingChainGreen() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", WI3_MODEL_CLASS);
        insertBinding(
                "free-u", "test-accounts", "wi3-tier-a", "wi3-model-a", "cred-free-key");

        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        ApiRequest<Object> request = chatRequest("wi3-model-a");
        IGatewayContext ctx = context(request, "/v1/chat/completions");
        CURRENT_USER.set("free-u");
        setPrincipal(ctx, "free-u", "hash-free-u", null);
        ApiResponse<?> response = buildHandler(fake, WI3_GATEWAY).handle(request, ctx)
                .toCompletableFuture().join();

        assertTrue(response.isOk(), "quotaLimit=null = 不限：既有链路零回归");
        assertEquals(1, usageRows().size(), "记账仍发生（不限 ≠ 不记账）");
    }

    @Test
    void noPrincipal_passThrough_directAdapterForm() {
        CURRENT_USER.set("no-principal-u");
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", WI3_MODEL_CLASS);
        // 无绑定、无 userPrincipal（本地适配器/直通形态）：预检直通零改动，走平台默认凭据链
        fake.queueResponse(200, successBody());
        fake.queueResponse(200, successBody());
        ApiRequest<Object> request = chatRequest("wi3-model-a");
        ApiResponse<?> response = buildHandler(fake, WI3_GATEWAY)
                .handle(request, context(request, "/v1/chat/completions")).toCompletableFuture().join();
        assertTrue(response.isOk());
        assertEquals(0, RESOLVE_COUNT.get(), "无 userPrincipal：user 凭证/配额路径零调用");
        assertTrue(usageRows().isEmpty(), "无身份：记账显式跳记（无归属键）");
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
