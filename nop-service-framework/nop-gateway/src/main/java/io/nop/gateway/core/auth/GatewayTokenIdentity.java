package io.nop.gateway.core.auth;

import java.util.List;

/**
 * Token 解析结果（plan 2672 WI4，03-multi-user-access-design.md §3.2/§3.3）：
 * userId + roles + token 元数据（过期 / scope / 配额上限）。
 *
 * <p>纯 JDK 类型：本类型随 {@link IGatewayTokenResolver} 下沉 nop-gateway
 * （nop-gateway 不依赖任何 nop-ai-* 模块），实现方在 nop-ai-gateway 填充。</p>
 *
 * <p>scope 仅作元数据透传（Decision #6）：格式为逗号分隔的路由组/模型名 string 列，
 * 供 WI7 配额执行与后续 scope 判定消费；本计划无 403 scope 生产者。
 * 配额字段（quotaLimit）就位但配额执行不在本计划（WI7 owner）。</p>
 */
public class GatewayTokenIdentity {

    private final String userId;
    private final List<String> roles;
    private final Long expireTime;
    private final String scope;
    private final Long quotaLimit;

    /**
     * @param userId     用户身份，非空（空身份按失败处理，不产生匿名用户）
     * @param roles      角色（可空 = 空角色集）
     * @param expireTime token 过期时间（epoch millis；null = 无过期信息）
     * @param scope      逗号分隔的路由组/模型名（仅元数据透传；null = 未声明）
     * @param quotaLimit 配额上限（null = 未声明；执行属 WI7）
     */
    public GatewayTokenIdentity(String userId, List<String> roles, Long expireTime,
                                String scope, Long quotaLimit) {
        this.userId = userId;
        this.roles = roles == null ? List.of() : List.copyOf(roles);
        this.expireTime = expireTime;
        this.scope = scope;
        this.quotaLimit = quotaLimit;
    }

    public String getUserId() {
        return userId;
    }

    public List<String> getRoles() {
        return roles;
    }

    public Long getExpireTime() {
        return expireTime;
    }

    public String getScope() {
        return scope;
    }

    public Long getQuotaLimit() {
        return quotaLimit;
    }

    @Override
    public String toString() {
        // token 本体绝不进入 identity 对象：toString 不得泄漏任何凭据材料
        return "GatewayTokenIdentity{userId=" + userId + ", roles=" + roles
                + ", expireTime=" + expireTime + ", scope=" + scope + "}";
    }
}
