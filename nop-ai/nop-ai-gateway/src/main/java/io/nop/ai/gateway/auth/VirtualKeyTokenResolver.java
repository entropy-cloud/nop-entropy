package io.nop.ai.gateway.auth;

import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.TreeBean;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.api.core.exceptions.NopException;
import io.nop.ai.dao.entity.NopAiGatewayToken;
import io.nop.ai.dao.util.GatewayTokenHashes;
import io.nop.ai.gateway.error.NopAiGatewayErrors;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.gateway.core.auth.GatewayTokenIdentity;
import io.nop.gateway.core.auth.GatewayTokenShapes;
import io.nop.gateway.core.auth.IGatewayTokenResolver;
import io.nop.orm.IOrmTemplate;
import jakarta.inject.Inject;

import java.sql.Timestamp;
import java.util.List;

/**
 * 虚拟 key resolver（plan 2672 WI4 Phase 1，03-design §3.3）：hash 等值查表
 * {@code nop_ai_gateway_token}（只存 SHA-256 hex，Decision #4），过期/启停校验，
 * scope 元数据随结果返回（Decision #6：仅透传，本计划无 403 scope 生产者）。
 * 配额字段就位，配额执行属 WI7。
 *
 * <p>失败语义（防枚举）：查无 / 停用 / 过期一律抛
 * {@link NopAiGatewayErrors#ERR_AI_GATEWAY_TOKEN_INVALID}（建议 httpStatus 401），
 * 对外同形态同文案，不区分「token 不存在 / 无效 / 停用 / 过期」。</p>
 *
 * <p>supports 语义（评审 Minor-5）：仅做 token 形态判定——非空且非 JWT 形态即
 * 虚拟 key 形态候选；<b>查表绝不放入 supports</b>，查表失败一律走 resolve 失败
 * 路径（防「查表失败折叠成 not-supported」降级绕过）。</p>
 *
 * <p>显式裁定（plan 2672 Phase 2）：本 resolver 不做解析结果缓存——查表本身廉价
 * 且 token 表启停需即时生效，进程内无失效广播手段。</p>
 */
public class VirtualKeyTokenResolver implements IGatewayTokenResolver {

    @Inject
    protected IDaoProvider daoProvider;

    @Inject
    protected IOrmTemplate ormTemplate;

    public void setDaoProvider(IDaoProvider daoProvider) {
        this.daoProvider = daoProvider;
    }

    public void setOrmTemplate(IOrmTemplate ormTemplate) {
        this.ormTemplate = ormTemplate;
    }

    private IEntityDao<NopAiGatewayToken> dao() {
        if (daoProvider == null) {
            throw new IllegalStateException("VirtualKeyTokenResolver: daoProvider not configured");
        }
        return daoProvider.daoFor(NopAiGatewayToken.class);
    }

    @Override
    public boolean supports(String token) {
        // 形态判定（评审 Minor-5）：非空且非 JWT 三段式 = 虚拟 key 形态候选。
        // 纯字符串判定，无查表/IO。
        return token != null && !token.isEmpty() && !GatewayTokenShapes.isJwtForm(token);
    }

    @Override
    public GatewayTokenIdentity resolve(String token) {
        // Decision #4：SHA-256 hex 小写，trim 不改大小写
        String hash = GatewayTokenHashes.sha256Hex(token);
        NopAiGatewayToken entity;
        if (ormTemplate != null) {
            entity = ormTemplate.runInSession(s -> dao().findFirstByQuery(byHashQuery(hash)));
        } else {
            entity = dao().findFirstByQuery(byHashQuery(hash));
        }
        // 防枚举：查无 / 停用 / 过期同码同文案
        if (entity == null || !Boolean.TRUE.equals(entity.getEnabled())) {
            throw rejectTokenInvalid();
        }
        Timestamp expireTime = entity.getExpireTime();
        if (expireTime != null && expireTime.getTime() <= System.currentTimeMillis()) {
            throw rejectTokenInvalid();
        }
        return new GatewayTokenIdentity(entity.getUserId(), List.of(),
                expireTime == null ? null : expireTime.getTime(),
                entity.getScope(), entity.getQuotaLimit(),
                // D1b（plan 2675 WI7）：虚拟 key 形态 tokenHash 取库值（同算法 SHA-256 hex）
                entity.getTokenHash(),
                // plan 2688 C7 R3：quotaUnit 字段填充（null = 回退全局键）
                entity.getQuotaUnit());
    }

    private static NopException rejectTokenInvalid() {
        return new NopException(NopAiGatewayErrors.ERR_AI_GATEWAY_TOKEN_INVALID);
    }

    private static QueryBean byHashQuery(String tokenHash) {
        QueryBean query = new QueryBean();
        query.setFilter(FilterBeans.eq("tokenHash", tokenHash));
        return query;
    }
}
