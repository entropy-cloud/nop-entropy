package io.nop.gateway.core.auth;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2672 WI4：JWT 形态判据（评审 Minor-5）——恰两个 '.' 且三段均可 base64url
 * 解码。supports 只做纯形态判定，禁止查表/网络 I/O。
 */
class GatewayTokenShapesTest {

    private static String jwt(String header, String payload, String signature) {
        return header + "." + payload + "." + signature;
    }

    private static String b64(String raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes());
    }

    @Test
    void typicalJwt_isJwtForm() {
        assertTrue(GatewayTokenShapes.isJwtForm(
                jwt(b64("{\"alg\":\"RS256\"}"), b64("{\"sub\":\"u1\"}"), "sig")));
    }

    @Test
    void exactlyTwoDots_required() {
        // 一个 '.'：两段式
        assertFalse(GatewayTokenShapes.isJwtForm(b64("h") + "." + b64("p")));
        // 三个 '.'：四段式
        assertFalse(GatewayTokenShapes.isJwtForm("a.b.c.d"));
        // 无 '.'
        assertFalse(GatewayTokenShapes.isJwtForm("plain-token"));
    }

    @Test
    void nonBase64UrlSegment_isNotJwtForm() {
        // 第二段含非法 base64url 字符（'!'）
        assertFalse(GatewayTokenShapes.isJwtForm(jwt(b64("h"), b64("p") + "!", "sig")));
        // header 段为空
        assertFalse(GatewayTokenShapes.isJwtForm(jwt("", b64("p"), "sig")));
        // signature 段为空
        assertFalse(GatewayTokenShapes.isJwtForm(jwt(b64("h"), b64("p"), "")));
    }

    @Test
    void virtualKeyShapes_areNotJwtForm() {
        assertFalse(GatewayTokenShapes.isJwtForm("sk-test-key-1234567"));
        assertFalse(GatewayTokenShapes.isJwtForm("user-001-key"));
        assertFalse(GatewayTokenShapes.isJwtForm(null));
        assertFalse(GatewayTokenShapes.isJwtForm(""));
    }
}
