package io.nop.ai.gateway.credential;

import com.sun.net.httpserver.HttpServer;
import io.nop.api.core.exceptions.NopException;
import io.nop.ai.gateway.error.NopAiGatewayErrors;
import io.nop.http.api.client.HttpClientConfig;
import io.nop.http.client.jdk.JdkHttpClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2673 WI5 Phase 2：外部发证接口 HTTP 适配器三态 fail-closed 测试（rule #25）——
 * 成功签发 / 非 2xx / 坏 JSON / 缺 accountKey / 超时 / url 未配置 全部显式拒绝
 * （{@code nop.err.ai.gateway.credential-service-failed} 403，Minimum Rules #24）；
 * 缓存命中（同键二次调用不触达服务端）；checkAccess 无列表能力直通契约。
 */
public class TestHttpUserModelCredentialResolver {

    static HttpServer server;
    static JdkHttpClient httpClient;
    static volatile int status = 200;
    static volatile String body = "{\"accountKey\":\"key-svc\",\"accountBaseUrl\":\"https://svc.example.com\"}";
    static volatile long sleepMs = 0;
    static final AtomicInteger HITS = new AtomicInteger();

    HttpUserModelCredentialResolver resolver;

    @BeforeAll
    static void initServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/issue", exchange -> {
            HITS.incrementAndGet();
            // 消费请求体（保持 keep-alive 语义干净）
            exchange.getRequestBody().readAllBytes();
            if (sleepMs > 0) {
                try {
                    Thread.sleep(sleepMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("content-type", "application/json");
            exchange.sendResponseHeaders(status, payload.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(payload);
            }
        });
        server.start();
        httpClient = new JdkHttpClient(new HttpClientConfig());
        httpClient.start();
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.stop(0);
        }
        if (httpClient != null) {
            httpClient.stop();
        }
    }

    @BeforeEach
    void setUp() {
        status = 200;
        body = "{\"accountKey\":\"key-svc\",\"accountBaseUrl\":\"https://svc.example.com\"}";
        sleepMs = 0;
        HITS.set(0);
        resolver = new HttpUserModelCredentialResolver();
        resolver.setUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/issue");
        resolver.setTimeoutMs(3000);
        resolver.setCacheTtlMs(60000L);
        resolver.setHttpClient(httpClient);
    }

    private static String failedCode() {
        return NopAiGatewayErrors.ERR_AI_GATEWAY_CREDENTIAL_SERVICE_FAILED.getErrorCode();
    }

    @Test
    void validResponse_issuesCredential() {
        UserModelCredential credential = resolver.resolve("u1", "test-accounts", "wi3-model-a", "tier-a");
        assertNotNull(credential);
        assertEquals("key-svc", credential.getAccountKey());
        assertEquals("https://svc.example.com", credential.getAccountBaseUrl());
        assertEquals(1, HITS.get());
    }

    @Test
    void cacheHitWithinTtl_noSecondServerCall() {
        resolver.resolve("u1", "test-accounts", "wi3-model-a", "tier-a");
        resolver.resolve("u1", "test-accounts", "wi3-model-a", "tier-a");
        assertEquals(1, HITS.get(), "同一 (userId, modelClass, model) 键 TTL 窗内走缓存");
    }

    @Test
    void server5xx_failClosed() {
        status = 500;
        NopException e = assertThrows(NopException.class,
                () -> resolver.resolve("u1", "test-accounts", "wi3-model-a", "tier-a"));
        assertEquals(failedCode(), e.getErrorCode(), "非 2xx = fail-closed 拒绝（评审 Minor 契约）");
    }

    @Test
    void badJson_failClosed() {
        body = "not-json{{";
        NopException e = assertThrows(NopException.class,
                () -> resolver.resolve("u1", "test-accounts", "wi3-model-a", "tier-a"));
        assertEquals(failedCode(), e.getErrorCode(), "坏 JSON = fail-closed 拒绝");
    }

    @Test
    void missingAccountKey_failClosed() {
        body = "{\"accountBaseUrl\":\"https://svc.example.com\"}";
        NopException e = assertThrows(NopException.class,
                () -> resolver.resolve("u1", "test-accounts", "wi3-model-a", "tier-a"));
        assertEquals(failedCode(), e.getErrorCode(), "缺 accountKey = fail-closed 拒绝");
    }

    @Test
    void timeout_failClosed() {
        sleepMs = 1500;
        resolver.setTimeoutMs(200);
        NopException e = assertThrows(NopException.class,
                () -> resolver.resolve("u1", "test-accounts", "wi3-model-a", "tier-a"));
        assertEquals(failedCode(), e.getErrorCode(), "超时 = fail-closed 拒绝");
    }

    @Test
    void urlNotConfigured_failClosed_noSilentPassThrough() {
        resolver.setUrl("");
        NopException e = assertThrows(NopException.class,
                () -> resolver.resolve("u1", "test-accounts", "wi3-model-a", "tier-a"));
        assertEquals(failedCode(), e.getErrorCode(), "url 未配置 = fail-closed，不静默直通");
    }

    @Test
    void responseValidUntilMs_capsCacheTtl() {
        body = "{\"accountKey\":\"key-svc\",\"validUntilMs\":" + (System.currentTimeMillis() + 1000) + "}";
        UserModelCredential credential = resolver.resolve("u1", "test-accounts", "wi3-model-a", "tier-a");
        assertNotNull(credential);
        assertTrue(credential.getValidUntilMs() <= System.currentTimeMillis() + 1000,
                "响应 validUntilMs 小于配置 TTL 时取响应值");
    }

    @Test
    void checkAccess_passThroughByContract() {
        // 无列表能力实现：预检直通（接口契约），per-candidate fail-closed 由 resolve 承担。
        resolver.checkAccess("u1");
        resolver.checkAccess(null);
    }

    @Test
    void userIdNull_zeroRegressionPassThrough() {
        assertNull(resolver.resolve(null, "test-accounts", "wi3-model-a", "tier-a"));
    }
}
