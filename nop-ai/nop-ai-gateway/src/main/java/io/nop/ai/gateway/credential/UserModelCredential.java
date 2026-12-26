package io.nop.ai.gateway.credential;

import java.util.Objects;

/**
 * user 维度凭证解析结果（plan 2673 WI5，03-design §3.2/§3.5）。
 *
 * <p><b>消费边界（评审 Major 裁定）</b>：本结果仅是 per-attempt 认证凭据源——
 * {@code sinkAuthHeader} 消费 {@link #getAccountKey()} 构造 Authorization；
 * {@link #getAccountBaseUrl()} 允许覆盖（baseUrl 非记账键）。
 * <b>禁止</b>覆写 ChatOptions.accountKey / PROP_ACCOUNT_KEY / ConcurrencyRegistry 键
 * （记账键 = candidate 键，§四.5 账号级物理约束裁定不变）。
 *
 * <p>{@link #getValidUntilMs()}（epoch millis）为缓存强制重解析下限（§3.5）；
 * 到期后允许并发重解析（§3.7 进程内近似声明，不做 single-flight）。
 */
public final class UserModelCredential {
    private final String provider;
    private final String accountKey;
    private final String accountBaseUrl;
    private final long validUntilMs;

    public UserModelCredential(String provider, String accountKey, String accountBaseUrl, long validUntilMs) {
        this.provider = provider;
        this.accountKey = accountKey;
        this.accountBaseUrl = accountBaseUrl;
        this.validUntilMs = validUntilMs;
    }

    public String getProvider() {
        return provider;
    }

    /**
     * @return per-attempt 认证凭据（Authorization 构造源）；非空
     */
    public String getAccountKey() {
        return accountKey;
    }

    /**
     * @return 后端 baseUrl 覆盖；null = 沿用 candidate/provider 根 baseUrl
     */
    public String getAccountBaseUrl() {
        return accountBaseUrl;
    }

    /**
     * @return 缓存有效期下限（epoch millis）；到期强制重解析
     */
    public long getValidUntilMs() {
        return validUntilMs;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof UserModelCredential))
            return false;
        UserModelCredential that = (UserModelCredential) o;
        return validUntilMs == that.validUntilMs && Objects.equals(provider, that.provider)
                && Objects.equals(accountKey, that.accountKey)
                && Objects.equals(accountBaseUrl, that.accountBaseUrl);
    }

    @Override
    public int hashCode() {
        return Objects.hash(provider, accountKey, accountBaseUrl, validUntilMs);
    }

    @Override
    public String toString() {
        // accountKey 为机密：只暴露掩码形态（与 ModelClassCandidate.toString() 的 *** 姿态一致）
        return "UserModelCredential{provider=" + provider + ", accountKey=***, accountBaseUrl="
                + accountBaseUrl + ", validUntilMs=" + validUntilMs + "}";
    }
}
