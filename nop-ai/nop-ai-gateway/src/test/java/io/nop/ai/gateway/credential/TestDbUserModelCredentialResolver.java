package io.nop.ai.gateway.credential;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.ai.dao.entity.NopAiUserAccount;
import io.nop.ai.gateway.error.NopAiGatewayErrors;
import io.nop.commons.cache.CacheConfig;
import io.nop.commons.cache.LocalCacheProvider;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.sql.SQL;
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

import java.util.Collection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2673 WI5 Phase 1 单元测试（rule #25 逐项映射）：user 绑定命中（精确/类级/优先级）、
 * 启停语义、无绑定部署模式判别（单用户回退平台默认 / 多用户 403）、有绑定全停用拒绝、
 * 缓存 TTL 与 validUntil 过期重解析、userId null 零回归直通（rule #24：拒绝路径显式
 * NopException，{@code nop.err.ai.gateway.*} 码段，不返回 null 放行也不回退）。
 *
 * <p>真实 ORM 栈（H2 DDL 由 model-first 生成实体推导）——先例
 * {@code TestVirtualKeyAuthChainE2E} 同款 harness；初始化级别
 * REGISTER_COMPONENT（orm-interceptor-cache 全局唯一约束，TestChannelSessionStore 先例）。
 */
public class TestDbUserModelCredentialResolver {

    static final String MULTI_USER_KEY = "nop.gateway.ai-auth.multi-user";
    static final String TTL_KEY = "nop.gateway.ai-auth.credential-cache-ttl-ms";

    static SimpleDataSource dataSource;
    static IJdbcTemplate jdbcTemplate;
    static OrmSessionFactoryBean factoryBean;
    static IOrmTemplate orm;
    static IDaoProvider daoProvider;

    DbUserModelCredentialResolver resolver;

    @BeforeAll
    static void initAll() throws Exception {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);

        dataSource = new SimpleDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:user-cred-test-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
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
        factoryBean.setGlobalCache(new LocalCacheProvider("user-cred-test", CacheConfig.newConfig(100)));
        factoryBean.setSequenceGenerator(new UuidSequenceGenerator());
        factoryBean.setColumnBinderEnhancer(new DefaultOrmColumnBinderEnhancer());
        factoryBean.init();

        IOrmSessionFactory sessionFactory = factoryBean.getObject();
        orm = new OrmTemplateImpl(sessionFactory);
        OrmDaoProvider ormDaoProvider = new OrmDaoProvider();
        ormDaoProvider.setOrmTemplate(orm);
        daoProvider = ormDaoProvider;

        Collection<? extends IEntityModel> tables = sessionFactory.getOrmModel().getEntityModelsInTopoOrder();
        String createSql = new DdlSqlCreator(jdbcTemplate.getDialectForQuerySpace(null)).createTables(tables, false);
        jdbcTemplate.executeMultiSql(new SQL(createSql));
    }

    @AfterAll
    static void tearDownAll() {
        if (factoryBean != null) {
            factoryBean.destroy();
        }
    }

    @BeforeEach
    void setUp() {
        // 每测试清表：类级绑定行（model NULL）跨测试共享会污染 uk 唯一键与查询语义
        jdbcTemplate.executeMultiSql(new SQL("delete from nop_ai_user_account"));
        resolver = new DbUserModelCredentialResolver();
        resolver.setDaoProvider(daoProvider);
        resolver.setOrmTemplate(orm);
    }

    @AfterEach
    void tearDown() {
        AppConfig.getConfigProvider().assignConfigValue(MULTI_USER_KEY, null);
        AppConfig.getConfigProvider().assignConfigValue(TTL_KEY, null);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", null);
    }

    void insertBinding(String id, String userId, String provider, String modelClass, String model,
                       String accountKey, Integer priority, boolean enabled) {
        IEntityDao<NopAiUserAccount> dao = daoProvider.daoFor(NopAiUserAccount.class);
        NopAiUserAccount entity = dao.newEntity();
        entity.setId(id);
        entity.setUserId(userId);
        entity.setProvider(provider);
        entity.setModelClass(modelClass);
        entity.setModel(model);
        entity.setAccountKey(accountKey);
        entity.setPriority(priority);
        entity.setEnabled(enabled);
        entity.setVersion(1);
        dao.saveEntity(entity);
    }

    @Test
    void exactBindingHit_returnsBoundAccountKey_highestPriorityWins() {
        insertBinding("b-low", "u1", "test-accounts", "tier-a", "wi3-model-a", "key-low", 1, true);

        UserModelCredential credential = resolver.resolve("u1", "test-accounts", "wi3-model-a", "tier-a");
        assertNotNull(credential);
        assertEquals("key-low", credential.getAccountKey());
        assertTrue(credential.getValidUntilMs() > System.currentTimeMillis(), "结果携带 validUntil");
    }

    @Test
    void classLevelBinding_modelNull_hitForClassMembers() {
        insertBinding("b-class", "u1", "test-accounts", "tier-a", null, "key-class", 1, true);

        UserModelCredential credential = resolver.resolve("u1", "test-accounts", "wi3-model-b", "tier-a");
        assertNotNull(credential, "类级绑定（model NULL）对类内成员生效（三级回退第 2 级）");
        assertEquals("key-class", credential.getAccountKey());
    }

    @Test
    void exactBindingPreferredOverClassLevel() {
        insertBinding("b-exact", "u1", "test-accounts", "tier-a", "wi3-model-a", "key-exact", 1, true);
        insertBinding("b-class", "u1", "test-accounts", "tier-a", null, "key-class", 9, true);

        UserModelCredential credential = resolver.resolve("u1", "test-accounts", "wi3-model-a", "tier-a");
        assertEquals("key-exact", credential.getAccountKey(), "三级回退：精确 > 类级");
    }

    @Test
    void noBinding_multiUser_resolveNull_checkAccessThrowsNoBinding() {
        AppConfig.getConfigProvider().assignConfigValue(MULTI_USER_KEY, true);

        assertNull(resolver.resolve("u-nobody", "test-accounts", "wi3-model-a", "tier-a"),
                "多用户无绑定 = 候选未覆盖（返回 null，调用方排除候选继续游走）");

        NopException e = assertThrows(NopException.class, () -> resolver.checkAccess("u-nobody"));
        assertEquals(NopAiGatewayErrors.ERR_AI_GATEWAY_USER_NO_BINDING.getErrorCode(), e.getErrorCode(),
                "rule #24：多用户无绑定显式抛 nop.err.ai.gateway.* 403，不静默放行");
    }

    @Test
    void allBindingsDisabled_multiUser_checkAccessThrows_noFallback() {
        AppConfig.getConfigProvider().assignConfigValue(MULTI_USER_KEY, true);
        insertBinding("b-disabled", "u-off", "test-accounts", "tier-a", "wi3-model-a", "key-off", 1, false);

        NopException e = assertThrows(NopException.class, () -> resolver.checkAccess("u-off"));
        assertEquals(NopAiGatewayErrors.ERR_AI_GATEWAY_USER_BINDING_DISABLED.getErrorCode(), e.getErrorCode(),
                "有绑定但全部停用 → 一律拒绝不回退（03-design §3.2）");
        assertNull(resolver.resolve("u-off", "test-accounts", "wi3-model-a", "tier-a"),
                "停用绑定行不参与 resolve（enabled 在查询内生效）");
    }

    @Test
    void noBinding_singleUser_fallbackToPlatformDefault() {
        // 单用户模式（multi-user 缺省 false）：回退平台默认凭据（resolveApiKey 既有路径）。
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.test-accounts.api-key", "key-platform");

        UserModelCredential credential = resolver.resolve("u1", "test-accounts", "wi3-model-a", "tier-a");
        assertNotNull(credential, "单用户模式无绑定回退平台默认（零回归路径）");
        assertEquals("key-platform", credential.getAccountKey());
        assertNull(credential.getAccountBaseUrl(), "回退结果不携带 baseUrl 覆盖");
    }

    @Test
    void noBinding_singleUser_checkAccessPasses_zeroRegression() {
        // 单用户模式（缺省）：预检直通（G-4 硬门禁——整条 user 凭证路径零改动）。
        resolver.checkAccess("u-nobody");
    }

    @Test
    void cacheWithinTtl_noRequery_validUntilExpiryForcesResolve() {
        insertBinding("b-ttl", "u-cache", "test-accounts", "tier-a", "wi3-model-a", "key-old", 1, true);
        AppConfig.getConfigProvider().assignConfigValue(TTL_KEY, 60000L);

        UserModelCredential first = resolver.resolve("u-cache", "test-accounts", "wi3-model-a", "tier-a");
        assertEquals("key-old", first.getAccountKey());

        // TTL 窗内变更绑定（绕过 ORM 会话直改 DB）→ 缓存命中返回旧值（不重查）
        jdbcTemplate.executeMultiSql(
                new SQL("update nop_ai_user_account set account_key = 'key-new' where id = 'b-ttl'"));
        UserModelCredential cached = resolver.resolve("u-cache", "test-accounts", "wi3-model-a", "tier-a");
        assertEquals("key-old", cached.getAccountKey(), "缓存键 (userId, modelClass, model)，TTL 窗内命中");
    }

    @Test
    void zeroTtl_expiryForcesRequery_afterBindingChange() {
        insertBinding("b-ttl0", "u-exp", "test-accounts", "tier-a", "wi3-model-a", "key-old", 1, true);
        // TTL=0 → 结果 validUntil=now 立即过期 → 每次调用强制重解析（§3.5，§3.7 允许并发重解析）
        AppConfig.getConfigProvider().assignConfigValue(TTL_KEY, 0L);
        assertEquals("key-old", resolver.resolve("u-exp", "test-accounts", "wi3-model-a", "tier-a").getAccountKey());

        jdbcTemplate.executeMultiSql(
                new SQL("update nop_ai_user_account set account_key = 'key-new' where id = 'b-ttl0'"));
        assertEquals("key-new", resolver.resolve("u-exp", "test-accounts", "wi3-model-a", "tier-a").getAccountKey(),
                "validUntil 过期强制重解析");
    }

    @Test
    void userIdNull_zeroRegressionPassThrough() {
        // 无用户形态（本地适配器）：resolve 返回 null / checkAccess 直通，零回归。
        assertNull(resolver.resolve(null, "test-accounts", "wi3-model-a", "tier-a"));
        resolver.checkAccess(null);
    }
}
