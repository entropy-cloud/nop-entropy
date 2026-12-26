package io.nop.ai.gateway.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 虚拟 key hash（plan 2672 WI4 Decision #4）：存库值 = SHA-256(normalizedToken)
 * 的 hex 小写。无盐——查表等值匹配禁止 per-token salt。
 *
 * <p>归一规则：trim 前后空白后按原样 UTF-8 编码（<b>不</b>改大小写——token 是
 * 大小写敏感凭据）。</p>
 */
public final class GatewayTokenHashes {

    private GatewayTokenHashes() {
    }

    /**
     * @return SHA-256 hex（64 个小写字符）
     */
    public static String sha256Hex(String token) {
        if (token == null) {
            throw new IllegalArgumentException("token must not be null");
        }
        String normalized = token.trim();
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
        byte[] bytes = digest.digest(normalized.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
