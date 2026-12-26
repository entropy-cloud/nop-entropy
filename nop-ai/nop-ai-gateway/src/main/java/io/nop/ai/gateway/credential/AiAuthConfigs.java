package io.nop.ai.gateway.credential;

import io.nop.api.core.config.IConfigReference;
import io.nop.api.core.util.SourceLocation;

import static io.nop.api.core.config.AppConfig.varRef;

/**
 * AI 网关多用户接入配置读取点（plan 2673 WI5，03-multi-user-access-design.md §3.1.1/§3.2/§3.5）。
 *
 * <p>{@code nop.gateway.ai-auth.multi-user}（默认 false）是部署模式判别的唯一 Java 侧读取点：
 * 此前该键仅以 beans {@code <if-property>} 条件形态存在（beans.xml:377），WI5 起供
 * 凭证 resolver 的回退判定与预检快路径消费。单用户模式（缺省）下整条 user 凭证路径
 * 零改动（G-4 硬门禁）。
 *
 * <p>外部发证接口适配器的配置键（credential-service.url / timeout-ms / cache-ttl-ms）
 * 经 beans {@code @cfg:} 注入 {@link HttpUserModelCredentialResolver}，不在本接口重复声明
 * （单一事实源：beans 装配是键的唯一定义点）。
 */
public interface AiAuthConfigs {
    SourceLocation s_loc = SourceLocation.fromClass(AiAuthConfigs.class);

    /**
     * 多用户部署模式开关（默认 false = 单用户零回归基线；true = 无绑定 403 fail-closed）。
     */
    IConfigReference<Boolean> CFG_AI_AUTH_MULTI_USER =
            varRef(s_loc, "nop.gateway.ai-auth.multi-user", Boolean.class, false);

    /**
     * 凭证解析缓存 TTL（毫秒，§3.5：键 (userId, modelClass, model)，结果携带 validUntil；
     * 平台默认回退结果的 TTL 取同一配置默认值）。
     */
    IConfigReference<Long> CFG_AI_AUTH_CREDENTIAL_CACHE_TTL_MS =
            varRef(s_loc, "nop.gateway.ai-auth.credential-cache-ttl-ms", Long.class, 60000L);
}
