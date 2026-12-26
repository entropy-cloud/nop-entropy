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
 * 供配额执行与 scope 判定消费。配额执行（quotaLimit 消费）落 plan 2675 WI7。</p>
 *
 * <p>plan 2675 WI7 D1b：新增 {@code tokenHash} 字段（SHA-256 hex 小写，与库值同算法）。
 * 载体裁定：VirtualKey resolver 查表取库值；JWT resolver 无表行 → hash = SHA-256(token)
 * 本地计算。它是 per-user 配额窗口键（03-design §3.5：token hash, 计量窗口）与审计
 * tokenHash(masked) 的同源数据；token 明文本体绝不进入本对象。</p>
 */
public class GatewayTokenIdentity {

    private final String userId;
    private final List<String> roles;
    private final Long expireTime;
    private final String scope;
    private final Long quotaLimit;
    private final String tokenHash;
    private final String quotaUnit;

    /**
     * @param userId     用户身份，非空（空身份按失败处理，不产生匿名用户）
     * @param roles      角色（可空 = 空角色集）
     * @param expireTime token 过期时间（epoch millis；null = 无过期信息）
     * @param scope      逗号分隔的路由组/模型名（仅元数据透传；null = 未声明）
     * @param quotaLimit 配额上限（null = 不限；执行属 plan 2675 WI7）
     */
    public GatewayTokenIdentity(String userId, List<String> roles, Long expireTime,
                                String scope, Long quotaLimit) {
        this(userId, roles, expireTime, scope, quotaLimit, null);
    }

    /**
     * D1b 全参构造（plan 2675 WI7）：SPI 形态变更回归面 = 两个 resolver 实现 + 既有测试构造器。
     *
     * @param tokenHash token 的 SHA-256 hex（小写，trim 后 UTF-8；null = 未知——JWT 形态
     *                  由 resolver 本地计算，虚拟 key 形态取库值；null 时配额预检直通）
     */
    public GatewayTokenIdentity(String userId, List<String> roles, Long expireTime,
                                String scope, Long quotaLimit, String tokenHash) {
        this(userId, roles, expireTime, scope, quotaLimit, tokenHash, null);
    }

    /**
     * plan 2688 C7 R3 全参构造（quotaUnit 加性扩展）：旧构造器保留编译兼容（quotaUnit
     * 缺省 null）。解析序（javadoc 契约）：字段非 null 以字段为准 → null 回退全局键
     * {@code nop.ai.gateway.cost.quota-unit} → token。credit 模式下 {@code quotaLimit}
     * 语义 = credit 上限（窗口计数器累加 costCredit，非 token 数）。
     *
     * @param quotaUnit 配额计量单位（token/credit；null = 回退全局键；非法值执行侧回退 token）
     */
    public GatewayTokenIdentity(String userId, List<String> roles, Long expireTime,
                                String scope, Long quotaLimit, String tokenHash,
                                String quotaUnit) {
        this.userId = userId;
        this.roles = roles == null ? List.of() : List.copyOf(roles);
        this.expireTime = expireTime;
        this.scope = scope;
        this.quotaLimit = quotaLimit;
        this.tokenHash = tokenHash;
        this.quotaUnit = quotaUnit;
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

    /**
     * D1b（plan 2675 WI7）：SHA-256 hex（小写）或 null（未知，配额预检直通）。
     */
    public String getTokenHash() {
        return tokenHash;
    }

    /**
     * plan 2688 C7 R3：配额计量单位（token/credit；null = 回退全局键）。
     * credit 模式下 {@link #getQuotaLimit()} 语义 = credit 上限。
     */
    public String getQuotaUnit() {
        return quotaUnit;
    }

    @Override
    public String toString() {
        // token 本体绝不进入 identity 对象：toString 不得泄漏任何凭据材料
        return "GatewayTokenIdentity{userId=" + userId + ", roles=" + roles
                + ", expireTime=" + expireTime + ", scope=" + scope + "}";
    }
}
