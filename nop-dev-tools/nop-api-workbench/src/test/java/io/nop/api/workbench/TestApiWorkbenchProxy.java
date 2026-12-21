/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench;

import com.sun.net.httpserver.HttpServer;
import io.nop.api.workbench.security.ApiWorkbenchProxy;
import io.nop.api.workbench.security.ProxyGuard;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestApiWorkbenchProxy {
    static HttpServer server;
    static final AtomicReference<String> lastAuthHeader = new AtomicReference<>();
    static final AtomicReference<String> lastCookieHeader = new AtomicReference<>();
    static final AtomicInteger redirectHits = new AtomicInteger();

    @BeforeAll
    static void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ok", exchange -> {
            lastAuthHeader.set(exchange.getRequestHeaders().getFirst("x-access-token"));
            lastCookieHeader.set(exchange.getRequestHeaders().getFirst("Cookie"));
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/hop1", exchange -> {
            redirectHits.incrementAndGet();
            exchange.getResponseHeaders().add("Location",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/ok");
            exchange.sendResponseHeaders(302, -1);
        });
        server.start();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    private static String base() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static ApiWorkbenchProxy newProxy() {
        return new ApiWorkbenchProxy(new ProxyGuard(null, true, 10));
    }

    @Test
    void forwardGetWithHeaderAllowlist() {
        Map<String, List<String>> headers = new HashMap<>();
        headers.put("x-access-token", List.of("tok-1"));
        headers.put("Authorization", List.of("Bearer t2"));
        headers.put("Cookie", List.of("secret=1"));
        headers.put("X-Custom-Business", List.of("biz"));
        headers.put("Connection", List.of("keep-alive"));

        ApiWorkbenchProxy.ProxyResult result = newProxy().forward(base() + "/ok", "GET", headers, null);
        assertEquals(200, result.status());
        assertEquals("{\"ok\":true}", new String(result.body(), StandardCharsets.UTF_8));
        assertEquals("tok-1", lastAuthHeader.get());
        assertNull(lastCookieHeader.get());
        assertNull(result.headers().get("Transfer-Encoding"));
        assertTrue(result.headers().get("Content-type") != null
                || result.headers().get("Content-Type") != null);
    }

    @Test
    void redirectsAreFollowedAndReValidated() {
        ApiWorkbenchProxy.ProxyResult result = newProxy().forward(base() + "/hop1", "GET", null, null);
        assertEquals(200, result.status());
        assertEquals(1, redirectHits.get());
        assertEquals("{\"ok\":true}", new String(result.body(), StandardCharsets.UTF_8));
    }

    @Test
    void guardDeniesUnlistedHostThroughForwarder() {
        // 127.0.0.1 is listed by default; use a strict guard to prove denial path
        redirectHits.set(0);
        ApiWorkbenchProxy strict = new ApiWorkbenchProxy(new ProxyGuard(Set.of(), true, 10));
        assertThrows(Exception.class, () -> strict.forward(base() + "/ok", "GET", null, null));
        assertEquals(0, redirectHits.get());
    }

    @Test
    void requestHeaderFiltering() {
        Map<String, List<String>> headers = new HashMap<>();
        headers.put("Content-Type", List.of("application/json"));
        headers.put("x-access-token", List.of("t"));
        headers.put("Cookie", List.of("a=1"));
        headers.put("Transfer-Encoding", List.of("chunked"));

        Map<String, List<String>> filtered = ApiWorkbenchProxy.filterRequestHeaders(headers);
        assertEquals(Set.of("content-type", "x-access-token"), filtered.keySet());
        assertFalse(filtered.containsKey("cookie"));
        assertFalse(filtered.containsKey("transfer-encoding"));
    }

    @Test
    void headerInjectionRejected() {
        assertEquals("", ApiWorkbenchProxy.normalizeHeader("X-Evil\nXX"));
        assertEquals("", ApiWorkbenchProxy.normalizeHeader("X-Evil\rXX"));
        assertEquals("x-ok", ApiWorkbenchProxy.normalizeHeader(" X-OK "));
    }
}
