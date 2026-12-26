package io.nop.ai.gateway.auth;

import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jose.util.Resource;
import com.nimbusds.jose.util.ResourceRetriever;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.nop.ai.dao.util.GatewayTokenHashes;
import io.nop.api.core.exceptions.NopException;
import io.nop.gateway.core.auth.GatewayTokenIdentity;
import io.nop.gateway.core.auth.GatewayTokenShapes;
import io.nop.gateway.core.auth.IGatewayTokenResolver;

import java.io.IOException;
import java.net.URL;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_JWT_CONFIG_MISSING;
import static io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_JWT_INVALID;
import static io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_JWKS_UNAVAILABLE;

/**
 * Keycloak JWT resolver（plan 2672 WI4 Phase 2，03-design §3.3）：JWKS 本地缓存
 * （TTL + kid 未命中时失效刷新一次）、iss/aud/exp 校验、claims 映射
 * {@code preferred_username}（缺失回退 {@code sub}）→ userId、
 * {@code realm_access.roles} → roles。
 *
 * <p>解析结果缓存（仅 JWT 侧，03-design §3.5）：键 = token hash（对齐 owner 表），
 * TTL = min(剩余寿命, 配置值)；签名失败/过期不缓存。线程安全：volatile 快照 +
 * 重复拉取无害（多实例进程内独立缓存，§3.7）。</p>
 *
 * <p>失败语义：全部 fail-closed 401 形态（签名/iss/aud/exp/claims 缺失 →
 * ERR_AI_GATEWAY_JWT_INVALID；JWKS 不可达 / kid 持续未命中 →
 * ERR_AI_GATEWAY_JWKS_UNAVAILABLE；部署配置缺失 → ERR_AI_GATEWAY_JWT_CONFIG_MISSING），
 * 不降级放行。</p>
 */
public class KeycloakJwtTokenResolver implements IGatewayTokenResolver {

    /** JWKS 缓存默认 TTL（30 分钟）。 */
    public static final long DEFAULT_JWKS_CACHE_TTL_MS = 300_000L;
    /** 结果缓存默认 TTL（1 分钟）。 */
    public static final long DEFAULT_RESULT_CACHE_TTL_MS = 60_000L;

    private volatile String jwksUri;
    private volatile String issuer;
    private volatile String audience;
    private volatile long jwksCacheTtlMs = DEFAULT_JWKS_CACHE_TTL_MS;
    private volatile long resultCacheTtlMs = DEFAULT_RESULT_CACHE_TTL_MS;

    private volatile ResourceRetriever resourceRetriever = new DefaultResourceRetriever(3000, 3000);

    /** JWKS 缓存快照（volatile 整体替换，读无锁）。 */
    private volatile JwksSnapshot jwksSnapshot;

    /** 结果缓存：键 = token hash（Decision #4 同源归一）。 */
    private final Map<String, CachedIdentity> resultCache = new HashMap<>();

    public void setJwksUri(String jwksUri) {
        this.jwksUri = jwksUri;
    }

    public void setIssuer(String issuer) {
        this.issuer = issuer;
    }

    public void setAudience(String audience) {
        this.audience = audience;
    }

    public void setJwksCacheTtlMs(long jwksCacheTtlMs) {
        this.jwksCacheTtlMs = jwksCacheTtlMs;
    }

    public void setResultCacheTtlMs(long resultCacheTtlMs) {
        this.resultCacheTtlMs = resultCacheTtlMs;
    }

    public void setResourceRetriever(ResourceRetriever resourceRetriever) {
        this.resourceRetriever = resourceRetriever;
    }

    @Override
    public boolean supports(String token) {
        // 形态判定（评审 Minor-5）：恰两个 '.' 且三段均可 base64url 解码。纯判定，无 IO。
        return GatewayTokenShapes.isJwtForm(token);
    }

    @Override
    public GatewayTokenIdentity resolve(String token) {
        if (jwksUri == null || jwksUri.isEmpty() || issuer == null || issuer.isEmpty()) {
            // fail-closed：未配置 issuer/jwks-uri 的部署不得放行任何 JWT
            throw new NopException(ERR_AI_GATEWAY_JWT_CONFIG_MISSING);
        }

        // 结果缓存：键 = token hash（03-design §3.5 owner 表），TTL = min(剩余寿命, 配置值)
        String hash = GatewayTokenHashes.sha256Hex(token);
        CachedIdentity cached = resultCache.get(hash);
        long now = System.currentTimeMillis();
        if (cached != null && cached.expireAt > now) {
            return cached.identity;
        }

        SignedJWT jwt = parseSignedJwt(token);
        verifySignature(jwt, now);
        GatewayTokenIdentity identity;
        try {
            JWTClaimsSet claims = verifyClaims(jwt, now);
            identity = mapIdentity(claims, hash);
        } catch (ParseException e) {
            // claims 解析失败 = fail-closed 401（防枚举统一码）
            throw new NopException(ERR_AI_GATEWAY_JWT_INVALID).param("msg", "claims parse failed");
        }
        long remaining = identity.getExpireTime() != null ? identity.getExpireTime() - now : 0L;
        long ttl = Math.min(remaining, resultCacheTtlMs);
        // exp 校验已保证 remaining > 0（03-design §3.5：min(剩余寿命, 配置值)）；
        // 签名失败/过期走异常路径，不进缓存
        synchronized (resultCache) {
            resultCache.put(hash, new CachedIdentity(identity, now + Math.max(ttl, 0L)));
        }
        return identity;
    }

    private SignedJWT parseSignedJwt(String token) {
        try {
            return SignedJWT.parse(token);
        } catch (ParseException e) {
            throw new NopException(ERR_AI_GATEWAY_JWT_INVALID).param("msg", "JWT parse failed");
        }
    }

    private void verifySignature(SignedJWT jwt, long now) {
        String kid = jwt.getHeader().getKeyID();
        JWKSet jwks = obtainJwkSet(kid, now);
        JWK jwk = kid == null ? null : jwks.getKeyByKeyId(kid);
        if (jwk == null) {
            throw new NopException(ERR_AI_GATEWAY_JWKS_UNAVAILABLE).param("msg", "unknown kid");
        }
        try {
            JWSVerifier verifier = createVerifier(jwk);
            if (!jwt.verify(verifier)) {
                throw new NopException(ERR_AI_GATEWAY_JWT_INVALID).param("msg", "signature invalid");
            }
        } catch (NopException e) {
            throw e;
        } catch (Exception e) {
            throw new NopException(ERR_AI_GATEWAY_JWT_INVALID).param("msg", "signature verification failed");
        }
    }

    private JWSVerifier createVerifier(JWK jwk) throws Exception {
        if (jwk instanceof RSAKey) {
            return new RSASSAVerifier((RSAKey) jwk);
        }
        if (jwk instanceof ECKey) {
            return new ECDSAVerifier((ECKey) jwk);
        }
        throw new IllegalStateException("unsupported JWK type: " + jwk.getClass().getName());
    }

    /**
     * 取 JWKS：缓存新鲜且包含 kid → 直接用；否则强制拉取一次（kid 未命中失效刷新，
     * 03-design §3.3）。拉取失败 / 拉取后仍无 kid → fail-closed。
     */
    private JWKSet obtainJwkSet(String kid, long now) {
        JwksSnapshot snapshot = jwksSnapshot;
        if (snapshot != null && snapshot.loadedAt + jwksCacheTtlMs > now
                && (kid == null || snapshot.jwkSet.getKeyByKeyId(kid) != null)) {
            return snapshot.jwkSet;
        }
        return refreshJwkSet();
    }

    private JWKSet refreshJwkSet() {
        try {
            Resource resource = resourceRetriever.retrieveResource(new URL(jwksUri));
            JWKSet jwkSet = JWKSet.parse(resource.getContent());
            jwksSnapshot = new JwksSnapshot(jwkSet, System.currentTimeMillis());
            return jwkSet;
        } catch (IOException | ParseException e) {
            throw new NopException(ERR_AI_GATEWAY_JWKS_UNAVAILABLE)
                    .param("msg", "JWKS endpoint unreachable");
        }
    }

    private JWTClaimsSet verifyClaims(SignedJWT jwt, long now) throws ParseException {
        JWTClaimsSet claims;
        try {
            claims = jwt.getJWTClaimsSet();
        } catch (ParseException e) {
            throw new NopException(ERR_AI_GATEWAY_JWT_INVALID).param("msg", "claims parse failed");
        }
        if (!issuer.equals(claims.getIssuer())) {
            throw new NopException(ERR_AI_GATEWAY_JWT_INVALID).param("msg", "issuer mismatch");
        }
        if (audience != null && !audience.isEmpty() && !claims.getAudience().contains(audience)) {
            throw new NopException(ERR_AI_GATEWAY_JWT_INVALID).param("msg", "audience mismatch");
        }
        // exp 必须在场且未过期（缺失 = fail-closed，不按无限期处理）
        java.util.Date exp = claims.getExpirationTime();
        if (exp == null || exp.getTime() <= now) {
            throw new NopException(ERR_AI_GATEWAY_JWT_INVALID).param("msg", "token expired");
        }
        return claims;
    }

    private GatewayTokenIdentity mapIdentity(JWTClaimsSet claims, String tokenHash) throws ParseException {
        // preferred_username 缺失回退 sub（03-design §3.3 claims 映射契约）
        String userId = claims.getStringClaim("preferred_username");
        if (userId == null || userId.isEmpty()) {
            userId = claims.getSubject();
        }
        if (userId == null || userId.isEmpty()) {
            // 无法确定身份 = 失败，不产生匿名用户（03-design §3.2）
            throw new NopException(ERR_AI_GATEWAY_JWT_INVALID).param("msg", "no identity claim");
        }
        List<String> roles = extractRealmRoles(claims);
        java.util.Date exp = claims.getExpirationTime();
        return new GatewayTokenIdentity(userId, roles,
                exp == null ? null : exp.getTime(), null, null,
                // D1b（plan 2675 WI7）：JWT 无表行 → hash = SHA-256(token) 本地计算
                //（resolve 期已按同算法算得，直接复用缓存键 hash）
                tokenHash);
    }

    @SuppressWarnings("unchecked")
    private static List<String> extractRealmRoles(JWTClaimsSet claims) {
        Object realmAccess = claims.getClaim("realm_access");
        if (!(realmAccess instanceof Map)) {
            return List.of();
        }
        Object roles = ((Map<String, Object>) realmAccess).get("roles");
        if (!(roles instanceof List)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (Object role : (List<Object>) roles) {
            if (role != null) {
                result.add(role.toString());
            }
        }
        return result;
    }

    /**
     * package-private 观察面（单测钉 TTL=min(剩余寿命, 配置值)）：返回指定 token 的
     * 结果缓存到期时间戳，未命中返回 null。生产代码不使用。
     */
    Long cachedExpireAt(String token) {
        String hash = GatewayTokenHashes.sha256Hex(token);
        CachedIdentity cached = resultCache.get(hash);
        return cached == null ? null : cached.expireAt;
    }

    private static final class JwksSnapshot {
        final JWKSet jwkSet;
        final long loadedAt;

        JwksSnapshot(JWKSet jwkSet, long loadedAt) {
            this.jwkSet = jwkSet;
            this.loadedAt = loadedAt;
        }
    }

    private static final class CachedIdentity {
        final GatewayTokenIdentity identity;
        final long expireAt;

        CachedIdentity(GatewayTokenIdentity identity, long expireAt) {
            this.identity = identity;
            this.expireAt = expireAt;
        }
    }
}
