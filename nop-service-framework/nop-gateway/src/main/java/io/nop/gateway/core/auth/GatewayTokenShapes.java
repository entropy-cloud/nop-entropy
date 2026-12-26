package io.nop.gateway.core.auth;

import java.util.Base64;

/**
 * Token 形态判据（plan 2672 WI4，评审 Minor-5 裁定）：supports 只做纯字符串形态
 * 判定，禁止查表/网络 I/O。
 *
 * <p>JWT 判据 = token 恰含两个 '.'（三段式）且三段均可 base64url 解码。虚拟 key
 * 形态候选 = 非空且非 JWT 形态。</p>
 */
public final class GatewayTokenShapes {

    private GatewayTokenShapes() {
    }

    /**
     * JWT 形态判定：恰两个 '.' 且 header/payload/signature 三段均可 base64url 解码。
     * 纯字符串判定，无 I/O。
     */
    public static boolean isJwtForm(String token) {
        if (token == null) {
            return false;
        }
        int first = token.indexOf('.');
        if (first <= 0) {
            return false;
        }
        int second = token.indexOf('.', first + 1);
        if (second < 0) {
            return false;
        }
        // 恰两个 '.'：第三段内不允许再出现 '.'
        if (token.indexOf('.', second + 1) >= 0) {
            return false;
        }
        String header = token.substring(0, first);
        String payload = token.substring(first + 1, second);
        String signature = token.substring(second + 1);
        return isBase64UrlSegment(header) && isBase64UrlSegment(payload)
                && isBase64UrlSegment(signature);
    }

    private static boolean isBase64UrlSegment(String segment) {
        if (segment.isEmpty()) {
            return false;
        }
        try {
            Base64.getUrlDecoder().decode(segment);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
