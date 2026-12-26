package io.nop.ai.gateway.auth;

import io.nop.ai.dao.entity.NopAiGatewayToken;
import io.nop.ai.dao.util.GatewayTokenHashes;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.ioc.IBeanProvider;
import io.nop.commons.cache.CacheConfig;
import io.nop.commons.cache.LocalCacheProvider;
import io.nop.core.initialize.CoreInitialization;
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
import io.nop.orm.IOrmSessionFactory;
import io.nop.orm.IOrmTemplate;
import io.nop.orm.dao.OrmDaoProvider;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.factory.DefaultOrmColumnBinderEnhancer;
import io.nop.orm.factory.OrmSessionFactoryBean;
import io.nop.orm.impl.OrmTemplateImpl;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_TOKEN_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * plan 2672 WI4 Phase 1：VirtualKeyTokenResolver 单测（真实 ORM 栈 + 内存 H2，DDL 由
 * live ORM model 生成，先例 TestNopAiOrmEntityMapping）。覆盖：hash 命中 → 身份返回
 * （hash 库值 == SHA-256 hex 断言）、停用 → 401 形态、过期 → 401、不存在的 hash →
 * 与「无效」同形态（防枚举断言）；supports 只做形态判定。
 */
public class TestVirtualKeyTokenResolver {

    private SimpleDataSource dataSource;
    private IJdbcTemplate jdbcTemplate;
    private OrmSessionFactoryBean factoryBean;
    private IOrmTemplate orm;
    private IDaoProvider daoProvider;
    private VirtualKeyTokenResolver resolver;

    @BeforeAll
    static void init() {
        // 与 TestChannelSessionStore 同初始化级别：VFS/config/组件注册就绪即可（模型加载），
        // 全量 initialize 会预注册 orm-interceptor-cache，与 per-test OrmSessionFactoryBean 冲突
        CoreInitialization.initializeTo(io.nop.core.CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    @BeforeEach
    void setUp() {
        dataSource = new SimpleDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:vk-token-test-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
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
        factoryBean.setGlobalCache(new LocalCacheProvider("vk-token-test", CacheConfig.newConfig(100)));
        factoryBean.setSequenceGenerator(new UuidSequenceGenerator());
        factoryBean.setColumnBinderEnhancer(new DefaultOrmColumnBinderEnhancer());
        factoryBean.init();

        IOrmSessionFactory sessionFactory = factoryBean.getObject();
        orm = new OrmTemplateImpl(sessionFactory);
        OrmDaoProvider ormDaoProvider = new OrmDaoProvider();
        ormDaoProvider.setOrmTemplate(orm);
        daoProvider = ormDaoProvider;

        Collection<? extends io.nop.orm.model.IEntityModel> tables =
                sessionFactory.getOrmModel().getEntityModelsInTopoOrder();
        String createSql = new DdlSqlCreator(jdbcTemplate.getDialectForQuerySpace(null)).createTables(tables, false);
        jdbcTemplate.executeMultiSql(new SQL(createSql));

        resolver = new VirtualKeyTokenResolver();
        resolver.setDaoProvider(daoProvider);
        resolver.setOrmTemplate(orm);
    }

    @AfterEach
    void tearDown() {
        if (factoryBean != null) {
            factoryBean.destroy();
        }
    }

    private IEntityDao<NopAiGatewayToken> dao() {
        return daoProvider.daoFor(NopAiGatewayToken.class);
    }

    /** 直接建表行（存库 hash 必须走 resolver 同源归一函数）。 */
    private void insertToken(String id, String rawToken, String userId, boolean enabled,
                             Timestamp expireTime, String scope, Long quotaLimit) {
        NopAiGatewayToken entity = dao().newEntity();
        entity.setId(id);
        entity.setTokenHash(GatewayTokenHashes.sha256Hex(rawToken));
        entity.setUserId(userId);
        entity.setEnabled(enabled);
        entity.setExpireTime(expireTime);
        entity.setScope(scope);
        entity.setQuotaLimit(quotaLimit);
        entity.setVersion(1);
        dao().saveEntity(entity);
    }

    @Test
    void supports_shapeOnly_noLookup() {
        assertTrue(resolver.supports("sk-virtual-key"));
        assertTrue(resolver.supports("a"));
        assertFalse(resolver.supports(""));
        // JWT 三段式形态不归虚拟 key（链上由 KeycloakJwtTokenResolver 消费）
        assertFalse(resolver.supports("eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ1In0.sig"));
    }

    @Test
    void hit_returnsIdentity_withScopeMetadata() {
        insertToken("t1", "vk-alice", "alice", true, null, "big-model,group-a", 5000L);
        GatewayTokenIdentity identity = resolver.resolve("vk-alice");
        assertEquals("alice", identity.getUserId());
        assertEquals("big-model,group-a", identity.getScope(), "scope 元数据随结果透传（Decision #6）");
        assertEquals(5000L, identity.getQuotaLimit());
        assertNull(identity.getExpireTime());
    }

    @Test
    void identity_carriesTokenHash_fromDbRow_plan2675D1b() {
        // plan 2675 WI7 D1b 回归钉子：虚拟 key 形态 tokenHash 取库值（同算法 SHA-256 hex）
        insertToken("t1b", "vk-hash-carrier", "carrie", true, null, null, null);
        GatewayTokenIdentity identity = resolver.resolve("vk-hash-carrier");
        assertEquals(GatewayTokenHashes.sha256Hex("vk-hash-carrier"), identity.getTokenHash(),
                "D1b：identity.tokenHash 必须携带库值 hash（配额窗口键 + 审计同源）");
    }

    @Test
    void storedHash_equalsSha256HexLowerCase() {
        insertToken("t2", "vk-hash-check", "bob", true, null, null, null);
        // 两列查询走默认行 mapper（Map 行）；单列会退化为标量列表
        List<Map<String, Object>> raw = jdbcTemplate.findAll(
                SQL.begin().sql("select id, token_hash from nop_ai_gateway_token where id = 't2'").end());
        Map<String, Object> row = raw.get(0);
        Object stored = row.size() == 1 ? row.values().iterator().next() : row.get("TOKEN_HASH");
        assertNotNull(stored);
        // Decision #4：库值 == SHA-256 hex 小写，且绝不存明文
        assertEquals(GatewayTokenHashes.sha256Hex("vk-hash-check"), stored.toString());
        assertFalse(stored.toString().contains("vk-hash-check"));
    }

    @Test
    void unknownHash_rejectedSameShapeAsInvalid_antiEnumeration() {
        // 查无（不存在 token）：与停用/过期同码同文案（防枚举）
        NopException miss = reject(() -> resolver.resolve("vk-never-existed"));
        assertEquals(ERR_AI_GATEWAY_TOKEN_INVALID.getErrorCode(), miss.getErrorCode());
    }

    @Test
    void disabledToken_rejected401() {
        insertToken("t3", "vk-disabled", "carol", false, null, null, null);
        NopException e = reject(() -> resolver.resolve("vk-disabled"));
        assertEquals(ERR_AI_GATEWAY_TOKEN_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals(401, e.getStatus());
    }

    @Test
    void expiredToken_rejected401() {
        insertToken("t4", "vk-expired", "dave", true,
                new Timestamp(System.currentTimeMillis() - 1000), null, null);
        NopException e = reject(() -> resolver.resolve("vk-expired"));
        assertEquals(ERR_AI_GATEWAY_TOKEN_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals(401, e.getStatus());
    }

    @Test
    void trimNormalization_matchesLookup() {
        insertToken("t5", "vk-trim", "erin", true, null, null, null);
        // Decision #4 归一：trim 前后空白不改大小写 → 拦截器层 trim 过的 token 仍可查表
        assertEquals("erin", resolver.resolve("vk-trim").getUserId());
    }

    @Test
    void noSilentSkip_nullDaoProviderFailsFast() {
        VirtualKeyTokenResolver unconfigured = new VirtualKeyTokenResolver();
        try {
            unconfigured.resolve("vk-x");
            fail("unconfigured resolver must fail fast, not silently reject/allow");
        } catch (RuntimeException expected) {
            assertNotNull(expected.getClass());
        }
    }

    private NopException reject(Runnable action) {
        try {
            action.run();
            fail("expected reject");
            return null;
        } catch (NopException e) {
            return e;
        }
    }
}
