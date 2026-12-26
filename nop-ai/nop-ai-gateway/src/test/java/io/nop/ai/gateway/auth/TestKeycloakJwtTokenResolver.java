package io.nop.ai.gateway.auth;

import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import io.nop.ai.dao.util.GatewayTokenHashes;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.initialize.CoreInitialization;
import io.nop.gateway.core.auth.GatewayTokenIdentity;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_JWT_CONFIG_MISSING;
import static io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_JWT_INVALID;
import static io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_JWKS_UNAVAILABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * plan 2672 WI4 Phase 2：KeycloakJwtTokenResolver 单测。本地生成 RSA 密钥对自签
 * JWT + 本地 JWKS 端点 stub（com.sun.net.httpserver），不依赖 Keycloak。
 * 覆盖：验签通过（claims 映射 preferred_username→userId、缺失回退 sub、
 * realm_access.roles→roles）/ 签名篡改 / exp 过期 / iss 不符 / aud 不符合 /
 * kid 轮换触发 JWKS 刷新 / 结果缓存 TTL=min(剩余寿命, 配置值) / JWKS 不可达
 * fail-closed / 部署配置缺失 fail-closed。
 */
public class TestKeycloakJwtTokenResolver {

    static final String ISSUER = "https://realm.example.com/realms/test";
    static final String AUDIENCE = "nop-gateway";

    static RSAKey rsaKey1;
    static RSAKey rsaKey2;
    static HttpServer jwksServer;
    static AtomicInteger jwksFetchCount;
    static AtomicReference<String> servedJwks;

    KeycloakJwtTokenResolver resolver;

    @BeforeAll
    static void initAll() throws Exception {
        CoreInitialization.initialize();
        rsaKey1 = new RSAKeyGenerator(2048).keyID("kid-1").generate();
        rsaKey2 = new RSAKeyGenerator(2048).keyID("kid-2").generate();
        jwksFetchCount = new AtomicInteger();
        servedJwks = new AtomicReference<>(new JWKSet(rsaKey1).toString());

        jwksServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jwksServer.createContext("/realms/test/protocol/openid-connect/certs", exchange -> {
            jwksFetchCount.incrementAndGet();
            byte[] body = servedJwks.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        jwksServer.start();
    }

    @AfterAll
    static void tearDownAll() {
        if (jwksServer != null) {
            jwksServer.stop(0);
        }
        CoreInitialization.destroy();
    }

    static String jwksUri() {
        return "http://127.0.0.1:" + jwksServer.getAddress().getPort()
                + "/realms/test/protocol/openid-connect/certs";
    }

    @BeforeEach
    void setUp() {
        servedJwks.set(new JWKSet(rsaKey1).toString());
        jwksFetchCount.set(0);
        resolver = newResolver();
    }

    static KeycloakJwtTokenResolver newResolver() {
        KeycloakJwtTokenResolver r = new KeycloakJwtTokenResolver();
        r.setJwksUri(jwksUri());
        r.setIssuer(ISSUER);
        r.setAudience(AUDIENCE);
        return r;
    }

    static String issueJwt(RSAKey key, Map<String, Object> claims, String issuer,
                           String audience, Date exp) throws Exception {
        JWSSigner signer = new RSASSASigner(key.toRSAPrivateKey());
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .issueTime(new Date(System.currentTimeMillis() - 5000))
                .expirationTime(exp);
        if (audience != null) {
            builder.audience(audience);
        }
        claims.forEach(builder::claim);
        SignedJWT jwt = new SignedJWT(
                new com.nimbusds.jose.JWSHeader.Builder(com.nimbusds.jose.JWSAlgorithm.RS256)
                        .keyID(key.getKeyID()).build(),
                builder.build());
        jwt.sign(signer);
        return jwt.serialize();
    }

    static String validJwt(RSAKey key) throws Exception {
        return issueJwt(key, Map.of("preferred_username", "alice", "sub", "sub-alice",
                "realm_access", Map.of("roles", List.of("role-a", "role-b"))),
                ISSUER, AUDIENCE, new Date(System.currentTimeMillis() + 600_000));
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    /** 断言 401 形态失败 + 指定错误码。 */
    static NopException reject(ThrowingRunnable action, String expectedErrorCode) {
        try {
            action.run();
            fail("expected reject with " + expectedErrorCode);
            return null;
        } catch (Exception e) {
            if (e instanceof NopException) {
                NopException ne = (NopException) e;
                assertEquals(expectedErrorCode, ne.getErrorCode(), "401 形态 + 预期错误码");
                assertEquals(401, ne.getStatus(), "失败路径统一 401（fail-closed）");
                return ne;
            }
            throw new IllegalStateException("unexpected failure type", e);
        }
    }

    @Test
    void validJwt_resolvesIdentityAndRoles() throws Exception {
        GatewayTokenIdentity identity = resolver.resolve(validJwt(rsaKey1));
        assertEquals("alice", identity.getUserId(), "preferred_username → userId");
        assertEquals(List.of("role-a", "role-b"), identity.getRoles(), "realm_access.roles → roles");
        assertTrue(identity.getExpireTime() != null && identity.getExpireTime() > System.currentTimeMillis());
    }

    @Test
    void identity_carriesLocalSha256TokenHash_plan2675D1b() throws Exception {
        // plan 2675 WI7 D1b 回归钉子：JWT 无表行 → hash = SHA-256(token) 本地计算
        String jwt = validJwt(rsaKey1);
        GatewayTokenIdentity identity = resolver.resolve(jwt);
        assertEquals(GatewayTokenHashes.sha256Hex(jwt), identity.getTokenHash(),
                "D1b：JWT 形态 tokenHash = SHA-256(token) 本地计算（配额窗口键同源）");
    }

    @Test
    void preferredUsernameMissing_fallsBackToSub() throws Exception {
        String jwt = issueJwt(rsaKey1, Map.of("sub", "sub-only"), ISSUER, AUDIENCE,
                new Date(System.currentTimeMillis() + 600_000));
        assertEquals("sub-only", resolver.resolve(jwt).getUserId());
    }

    @Test
    void noIdentityClaim_rejected() throws Exception {
        String jwt = issueJwt(rsaKey1, Map.of(), ISSUER, AUDIENCE,
                new Date(System.currentTimeMillis() + 600_000));
        reject(() -> resolver.resolve(jwt), ERR_AI_GATEWAY_JWT_INVALID.getErrorCode());
    }

    @Test
    void tamperedSignature_rejected() throws Exception {
        String jwt = validJwt(rsaKey1);
        String[] parts = jwt.split("\\.");
        String tampered = parts[0] + "." + parts[1] + ".ZmFrZQ";
        reject(() -> resolver.resolve(tampered), ERR_AI_GATEWAY_JWT_INVALID.getErrorCode());
    }

    @Test
    void wrongSignerKey_rejected() throws Exception {
        // kid-1 声明 + kid-2 私钥签名 → 验签失败（不缓存）
        SignedJWT jwt = SignedJWT.parse(validJwt(rsaKey1));
        JWSSigner wrongSigner = new RSASSASigner(rsaKey2.toRSAPrivateKey());
        SignedJWT re = new SignedJWT(jwt.getHeader(), jwt.getJWTClaimsSet());
        re.sign(wrongSigner);
        reject(() -> resolver.resolve(re.serialize()), ERR_AI_GATEWAY_JWT_INVALID.getErrorCode());
    }

    @Test
    void expiredToken_rejected() throws Exception {
        String jwt = issueJwt(rsaKey1, Map.of("sub", "u"), ISSUER, AUDIENCE,
                new Date(System.currentTimeMillis() - 1000));
        reject(() -> resolver.resolve(jwt), ERR_AI_GATEWAY_JWT_INVALID.getErrorCode());
    }

    @Test
    void missingExp_rejected() throws Exception {
        // exp 缺失 = fail-closed（不按无限期处理）
        String jwt = issueJwt(rsaKey1, Map.of("sub", "u"), ISSUER, AUDIENCE, null);
        reject(() -> resolver.resolve(jwt), ERR_AI_GATEWAY_JWT_INVALID.getErrorCode());
    }

    @Test
    void issuerMismatch_rejected() throws Exception {
        String jwt = issueJwt(rsaKey1, Map.of("sub", "u"), "https://evil.example.com", AUDIENCE,
                new Date(System.currentTimeMillis() + 600_000));
        reject(() -> resolver.resolve(jwt), ERR_AI_GATEWAY_JWT_INVALID.getErrorCode());
    }

    @Test
    void audienceMismatch_rejected() throws Exception {
        String jwt = issueJwt(rsaKey1, Map.of("sub", "u"), ISSUER, "other-client",
                new Date(System.currentTimeMillis() + 600_000));
        reject(() -> resolver.resolve(jwt), ERR_AI_GATEWAY_JWT_INVALID.getErrorCode());
    }

    @Test
    void kidRotation_triggersJwksRefreshAndSucceeds() throws Exception {
        // 旧 kid 缓存命中
        GatewayTokenIdentity first = resolver.resolve(validJwt(rsaKey1));
        assertEquals("alice", first.getUserId());
        int fetchesAfterFirst = jwksFetchCount.get();

        // 轮换：JWKS 只再提供 kid-2 → 新 kid token 触发强制刷新并验签成功
        servedJwks.set(new JWKSet(rsaKey2).toString());
        String newKidJwt = issueJwt(rsaKey2, Map.of("preferred_username", "bob", "sub", "sub-bob"),
                ISSUER, AUDIENCE, new Date(System.currentTimeMillis() + 600_000));
        GatewayTokenIdentity second = resolver.resolve(newKidJwt);
        assertEquals("bob", second.getUserId());
        assertTrue(jwksFetchCount.get() > fetchesAfterFirst, "kid 未命中必须触发 JWKS 刷新");
    }

    @Test
    void kidUnknownEvenAfterRefresh_rejected() throws Exception {
        servedJwks.set(new JWKSet(rsaKey2).toString());
        String unknownKid = issueJwt(rsaKey1, Map.of("sub", "u"), ISSUER, AUDIENCE,
                new Date(System.currentTimeMillis() + 600_000));
        reject(() -> resolver.resolve(unknownKid), ERR_AI_GATEWAY_JWKS_UNAVAILABLE.getErrorCode());
    }

    @Test
    void jwksEndpointDown_failsClosed() throws Exception {
        // JWKS 端点不可达（指向无监听端口）：fail-closed 401，不降级放行
        KeycloakJwtTokenResolver r = newResolver();
        r.setJwksUri("http://127.0.0.1:1/realms/test/protocol/openid-connect/certs");
        reject(() -> r.resolve(validJwt(rsaKey1)), ERR_AI_GATEWAY_JWKS_UNAVAILABLE.getErrorCode());
    }

    @Test
    void missingConfig_failsClosed() {
        KeycloakJwtTokenResolver unconfigured = new KeycloakJwtTokenResolver();
        reject(() -> unconfigured.resolve("a.b.c"), ERR_AI_GATEWAY_JWT_CONFIG_MISSING.getErrorCode());
    }

    @Test
    void resultCache_longLivedToken_ttlEqualsConfiguredValue() throws Exception {
        // 长寿命 token（剩余 600s >> 配置 60s）：缓存到期 = now + 配置 TTL（min 取配置值）
        long now = System.currentTimeMillis();
        KeycloakJwtTokenResolver r = newResolver();
        r.setResultCacheTtlMs(60_000);
        String jwt = validJwt(rsaKey1);
        r.resolve(jwt);
        Long expireAt = r.cachedExpireAt(jwt);
        assertTrue(expireAt != null, "success path must populate result cache");
        assertTrue(expireAt - now >= 55_000 && expireAt - now <= 65_000,
                "long-lived token cache TTL must equal configured value (60s), got " + (expireAt - now));
    }

    @Test
    void resultCache_ttlBoundedByRemainingLifetime() throws Exception {
        // 短寿命 token（剩余 ~2s << 配置 60s）：缓存到期 = min(剩余寿命, 配置值) = 剩余寿命，
        // 不存在「不过期 token 被缓存续命」（03-design §3.5）
        long now = System.currentTimeMillis();
        KeycloakJwtTokenResolver r = newResolver();
        r.setResultCacheTtlMs(60_000);
        String jwt = issueJwt(rsaKey1, Map.of("preferred_username", "short-lived"), ISSUER, AUDIENCE,
                new Date(now + 2_000));
        r.resolve(jwt);
        Long expireAt = r.cachedExpireAt(jwt);
        assertTrue(expireAt != null);
        assertTrue(expireAt - now <= 2_200,
                "short-lived token cache TTL must be bounded by remaining lifetime (~2s), got "
                        + (expireAt - now));
    }

    @Test
    void jwksSnapshotCache_noRefetchWhileFresh() throws Exception {
        resolver.resolve(validJwt(rsaKey1));
        int fetches = jwksFetchCount.get();
        // 同 token 命中结果缓存：零 JWKS 拉取
        resolver.resolve(validJwt(rsaKey1));
        assertEquals(fetches, jwksFetchCount.get());
        // 新 token（同 kid）命中 JWKS 快照缓存：零额外拉取
        String another = issueJwt(rsaKey1, Map.of("sub", "u2"), ISSUER, AUDIENCE,
                new Date(System.currentTimeMillis() + 600_000));
        resolver.resolve(another);
        assertEquals(fetches, jwksFetchCount.get());
        // RSASSAVerifier 冒烟：密钥对自洽
        JWSVerifier verifier = new RSASSAVerifier(rsaKey1.toRSAPublicKey());
        assertTrue(SignedJWT.parse(validJwt(rsaKey1)).verify(verifier));
    }
}
