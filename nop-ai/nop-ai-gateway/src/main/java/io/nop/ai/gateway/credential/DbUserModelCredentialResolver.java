package io.nop.ai.gateway.credential;

import io.nop.ai.core.service.LlmConfigHelper;
import io.nop.ai.dao.entity.NopAiUserAccount;
import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.TreeBean;
import io.nop.api.core.exceptions.NopException;
import io.nop.ai.gateway.error.NopAiGatewayErrors;
import io.nop.commons.util.StringHelper;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.orm.IOrmTemplate;
import jakarta.inject.Inject;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * user 凭证 DB 主实现（plan 2673 WI5 Phase 1，03-design §3.2/§3.5）：查表
 * {@code nop_ai_user_account}（userId × provider × modelClass × model 可空类级绑定 ×
 * priority × enabled），miss 按部署模式判别（§3.1.1）：单用户回退平台默认
 * {@code LlmConfigHelper.resolveApiKey} 既有路径（结果缓存 TTL 取配置默认值）；
 * 多用户返回 null（候选未覆盖）/ 预检 403（fail-closed）。
 *
 * <p><b>缓存</b>：键 {@code (userId, modelClass, model)}（§3.5），命中任一级查询均写入；
 * provider 不在键内——缓存命中仅在同 provider 下复用，跨 provider 候选各自查表（防串号）。
 * validUntil 过期允许并发重解析（§3.7，不做 single-flight）。
 *
 * <p><b>零回归</b>：userId null → 立即返回 null / 预检直通；单用户模式（缺省）预检恒直通。
 */
public class DbUserModelCredentialResolver implements IUserModelCredentialResolver {

    @Inject
    protected IDaoProvider daoProvider;

    @Inject
    protected IOrmTemplate ormTemplate;

    private final ConcurrentMap<String, UserModelCredential> cache = new ConcurrentHashMap<>();

    public void setDaoProvider(IDaoProvider daoProvider) {
        this.daoProvider = daoProvider;
    }

    public void setOrmTemplate(IOrmTemplate ormTemplate) {
        this.ormTemplate = ormTemplate;
    }

    private IEntityDao<NopAiUserAccount> dao() {
        if (daoProvider == null) {
            throw new IllegalStateException("DbUserModelCredentialResolver: daoProvider not configured");
        }
        return daoProvider.daoFor(NopAiUserAccount.class);
    }

    @Override
    public UserModelCredential resolve(String userId, String provider, String model, String modelClass) {
        if (StringHelper.isEmpty(userId)) {
            // 无用户形态（本地适配器 / 无 userPrincipal）：零回归直通。
            return null;
        }
        long now = System.currentTimeMillis();
        String cacheKey = userId + "|" + modelClass + "|" + model;
        UserModelCredential cached = cache.get(cacheKey);
        if (cached != null && providerEquals(cached.getProvider(), provider) && cached.getValidUntilMs() > now) {
            return cached;
        }
        NopAiUserAccount binding = findBinding(userId, provider, model, modelClass);
        if (binding != null) {
            UserModelCredential credential = new UserModelCredential(provider, binding.getAccountKey(),
                    binding.getAccountBaseUrl(), now + ttlMs());
            cache.put(cacheKey, credential);
            return credential;
        }
        if (Boolean.TRUE.equals(AiAuthConfigs.CFG_AI_AUTH_MULTI_USER.get())) {
            // 多用户模式：该候选未被覆盖 → null（调用方排除该候选继续游走，§3.1.1 fail-closed）。
            return null;
        }
        // 单用户模式（缺省）：回退平台默认凭据（既有 resolveApiKey 路径），结果缓存 TTL 取配置默认值。
        String apiKey = platformDefaultApiKey(provider);
        if (StringHelper.isEmpty(apiKey)) {
            return null;
        }
        UserModelCredential credential = new UserModelCredential(provider, apiKey, null, now + ttlMs());
        cache.put(cacheKey, credential);
        return credential;
    }

    @Override
    public void checkAccess(String userId) {
        if (StringHelper.isEmpty(userId)) {
            return;
        }
        if (!Boolean.TRUE.equals(AiAuthConfigs.CFG_AI_AUTH_MULTI_USER.get())) {
            // 单用户模式（缺省）：预检直通（零回归——无绑定回退平台默认，§3.1.1）。
            return;
        }
        List<NopAiUserAccount> bindings = findByFilter(FilterBeans.eq("userId", userId));
        if (bindings.isEmpty()) {
            throw new NopException(NopAiGatewayErrors.ERR_AI_GATEWAY_USER_NO_BINDING)
                    .param(NopAiGatewayErrors.ARG_USER_ID, userId);
        }
        boolean anyEnabled = bindings.stream().anyMatch(b -> Boolean.TRUE.equals(b.getEnabled()));
        if (!anyEnabled) {
            // 有绑定但全部停用：一律拒绝，不回退（§3.2 fail-closed）。
            throw new NopException(NopAiGatewayErrors.ERR_AI_GATEWAY_USER_BINDING_DISABLED)
                    .param(NopAiGatewayErrors.ARG_USER_ID, userId);
        }
    }

    /**
     * 三级回退前两级：(userId, provider, model) 精确 → (userId, provider, modelClass, model NULL)
     * 类级绑定；启停（enabled=true）在查询内生效，同键多行 tie-break = priority 最高。
     */
    private NopAiUserAccount findBinding(String userId, String provider, String model, String modelClass) {
        if (!StringHelper.isEmpty(model)) {
            NopAiUserAccount exact = pickHighestPriority(findByFilter(FilterBeans.and(
                    FilterBeans.eq("userId", userId),
                    FilterBeans.eq("provider", provider),
                    FilterBeans.eq("model", model),
                    FilterBeans.eq("enabled", true))));
            if (exact != null) {
                return exact;
            }
        }
        if (StringHelper.isEmpty(modelClass)) {
            return null;
        }
        return pickHighestPriority(findByFilter(FilterBeans.and(
                FilterBeans.eq("userId", userId),
                FilterBeans.eq("provider", provider),
                FilterBeans.eq("modelClass", modelClass),
                FilterBeans.isNull("model"),
                FilterBeans.eq("enabled", true))));
    }

    private List<NopAiUserAccount> findByFilter(TreeBean filter) {
        io.nop.api.core.beans.query.QueryBean query = new io.nop.api.core.beans.query.QueryBean();
        query.setFilter(filter);
        if (ormTemplate != null) {
            return ormTemplate.runInSession(s -> dao().findAllByQuery(query));
        }
        return dao().findAllByQuery(query);
    }

    private static NopAiUserAccount pickHighestPriority(List<NopAiUserAccount> rows) {
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        NopAiUserAccount best = rows.get(0);
        for (NopAiUserAccount row : rows) {
            if (row.getPriority() != null
                    && (best.getPriority() == null || row.getPriority() > best.getPriority())) {
                best = row;
            }
        }
        return best;
    }

    private static boolean providerEquals(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static long ttlMs() {
        Long ttl = AiAuthConfigs.CFG_AI_AUTH_CREDENTIAL_CACHE_TTL_MS.get();
        return ttl != null && ttl > 0 ? ttl : 0L;
    }

    /**
     * 平台默认凭据（既有路径，plan Current Baseline 裁定零改动消费）：候选 config 缺失
     * （provider 无 .llm.xml）= 无平台默认可用 → null（调用方按候选未覆盖处理）。
     */
    private static String platformDefaultApiKey(String provider) {
        try {
            return LlmConfigHelper.resolveApiKey(provider);
        } catch (NopException e) {
            return null;
        }
    }
}
