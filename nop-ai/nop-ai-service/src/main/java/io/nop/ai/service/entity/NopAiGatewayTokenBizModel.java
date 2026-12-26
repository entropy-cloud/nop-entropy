package io.nop.ai.service.entity;

import io.nop.ai.biz.INopAiGatewayTokenBiz;
import io.nop.ai.dao.entity.NopAiGatewayToken;
import io.nop.ai.dao.util.GatewayTokenHashes;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizMutation;
import io.nop.api.core.annotations.core.Name;
import io.nop.biz.crud.CrudBizModel;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.core.context.IServiceContext;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.orm.IOrmTemplate;
import jakarta.inject.Inject;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 网关虚拟 key BizModel（plan 2675 WI7 Phase 3 D4，one-api 自助生成模式）。
 *
 * <p><b>生成契约（03-design §3.3）</b>：明文只发生一次（创建响应返回），之后不可找回——
 * 库里只存 {@code GatewayTokenHashes.sha256Hex} hash（与 auth 校验同算法，生成的 key
 * 必须能过 resolver 查表）；两次生成必得不同 key（随机源）。生成失败（随机源异常等）
 * 显式抛错，绝不返回空明文（rule #24）。</p>
 */
@BizModel("NopAiGatewayToken")
public class NopAiGatewayTokenBizModel extends CrudBizModel<NopAiGatewayToken> implements INopAiGatewayTokenBiz {

    private static final String TOKEN_PREFIX = "sk-";
    private static final int RANDOM_BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();

    @Inject
    protected IDaoProvider daoProvider;

    @Inject
    protected IOrmTemplate ormTemplate;

    public NopAiGatewayTokenBizModel() {
        setEntityName(NopAiGatewayToken.class.getName());
    }

    public void setDaoProvider(IDaoProvider daoProvider) {
        this.daoProvider = daoProvider;
    }

    public void setOrmTemplate(IOrmTemplate ormTemplate) {
        this.ormTemplate = ormTemplate;
    }

    /**
     * 自助生成虚拟 key（D4/one-api 模式）：入参 scope/quotaLimit/expireTime；归属用户 =
     * 当前服务上下文用户（自助语义，缺失显式拒绝）；明文仅本次响应返回一次，落库只有 hash。
     *
     * @return {@code {token: 明文(仅此一次), tokenHash: hex, userId, scope, quotaLimit, expireTime, enabled}}
     */
    @BizMutation
    public Map<String, Object> generateToken(@Name("scope") String scope,
                                             @Name("quotaLimit") Long quotaLimit,
                                             @Name("expireTime") Timestamp expireTime,
                                             IServiceContext context) {
        String userId = context != null ? context.getUserId() : null;
        if (StringHelper.isEmpty(userId)) {
            // rule #24：无归属身份显式拒绝，不返回空明文
            throw new NopException(io.nop.ai.service.NopAiErrors.ERR_AI_TOKEN_GENERATE_USER_REQUIRED);
        }
        String plaintext = newToken();
        String hash = GatewayTokenHashes.sha256Hex(plaintext);

        NopAiGatewayToken entity = new NopAiGatewayToken();
        entity.setTokenHash(hash);
        entity.setUserId(userId);
        entity.setScope(scope);
        entity.setQuotaLimit(quotaLimit);
        entity.setExpireTime(expireTime);
        entity.setEnabled(true);
        tokenDao().saveEntity(entity);

        Map<String, Object> result = new LinkedHashMap<>();
        // 明文只出现在本响应（03-design §3.6 安全要点）；tokenHash 供管理面核对
        result.put("token", plaintext);
        result.put("tokenHash", hash);
        result.put("userId", entity.getUserId());
        result.put("scope", entity.getScope());
        result.put("quotaLimit", entity.getQuotaLimit());
        result.put("expireTime", entity.getExpireTime());
        result.put("enabled", entity.getEnabled());
        return result;
    }

    /**
     * 随机明文 key（{@code sk-} + 64 hex chars）。随机源异常 → 上抛（调用方转显式失败），
     * 不产出空/低熵 key。
     */
    String newToken() {
        byte[] bytes = new byte[RANDOM_BYTES];
        RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(TOKEN_PREFIX.length() + RANDOM_BYTES * 2);
        sb.append(TOKEN_PREFIX);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private IEntityDao<NopAiGatewayToken> tokenDao() {
        if (daoProvider == null) {
            throw new IllegalStateException("NopAiGatewayTokenBizModel: daoProvider not configured");
        }
        return daoProvider.daoFor(NopAiGatewayToken.class);
    }
}
