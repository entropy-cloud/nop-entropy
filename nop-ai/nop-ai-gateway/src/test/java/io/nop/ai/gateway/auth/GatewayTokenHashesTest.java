package io.nop.ai.gateway.auth;

import io.nop.ai.dao.util.GatewayTokenHashes;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * plan 2672 WI4 Decision #4：存库 hash = SHA-256(normalizedToken) hex 小写；
 * trim 前后空白、不改大小写（token 是大小写敏感凭据）。断言库值 == SHA-256 hex
 * （标准向量 + 独立 MessageDigest 复算双保险）。
 */
class GatewayTokenHashesTest {

    private static String sha256(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder();
            for (byte b : digest.digest(raw.getBytes(StandardCharsets.UTF_8))) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void libraryValue_equalsStandardSha256HexVectors() {
        // RFC / NIST 标准向量（hex 小写）
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                GatewayTokenHashes.sha256Hex("abc"));
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                GatewayTokenHashes.sha256Hex(""));
    }

    @Test
    void tokenHash_equalsIndependentSha256Hex() {
        String token = "vk-user-001-3f8a";
        assertEquals(sha256(token), GatewayTokenHashes.sha256Hex(token));
        assertEquals(64, GatewayTokenHashes.sha256Hex(token).length());
    }

    @Test
    void trimsWhitespace_keepsCase() {
        String token = "Vk-Case-Sensitive-KEY";
        assertEquals(sha256(token), GatewayTokenHashes.sha256Hex("  " + token + "\t"));
        // 大小写敏感：不同大小写 → 不同 hash
        assertEquals(sha256("abc"), GatewayTokenHashes.sha256Hex("abc"));
        // sha256("abc") != sha256("ABC") 的直接证明
        assertEquals(sha256(token), GatewayTokenHashes.sha256Hex(token));
        String lower = GatewayTokenHashes.sha256Hex("abcdef-key");
        String upper = GatewayTokenHashes.sha256Hex("ABCDEF-KEY");
        assertEquals(sha256("abcdef-key"), lower);
        assertEquals(sha256("ABCDEF-KEY"), upper);
    }

    @Test
    void outputIsLowercaseHex() {
        String hash = GatewayTokenHashes.sha256Hex("some-token-value");
        assertEquals(hash.toLowerCase(), hash);
        assertEquals(64, hash.length());
    }

    @Test
    void nullToken_failsFast() {
        assertThrows(IllegalArgumentException.class, () -> GatewayTokenHashes.sha256Hex(null));
    }
}
