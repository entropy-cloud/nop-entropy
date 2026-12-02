/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.stream.format.avro;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.apache.avro.Schema;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BS-5 regression pins (plan 2026-12-02 Phase 4): the subject-latest schema
 * cache must not be permanent —
 * <ol>
 *   <li>a successful {@code registerSchema} invalidates the same subject's
 *       cached entry (the post-register {@code getLatestSchema} observes the
 *       new latest);</li>
 *   <li>entries older than the injected TTL are re-fetched;</li>
 *   <li>a non-positive TTL fails fast at construction.</li>
 * </ol>
 * Mutation note: removing the {@code latestBySubject.remove(subject)} line in
 * {@code registerSchema} (or the TTL freshness check in {@code getLatestSchema})
 * turns pins 1/2 red respectively.
 */
class TestAvroRegistryCacheInvalidationBS5 {

    private static final String SCHEMA_V1 = """
            {"type":"record","name":"User","fields":[{"name":"name","type":"string"}]}
            """;

    private static final String SCHEMA_V2 = """
            {"type":"record","name":"User","fields":[
              {"name":"name","type":"string"},
              {"name":"email","type":["null","string"],"default":null}]}
            """;

    private HttpServer registry;
    private final ConcurrentHashMap<String, String> latestBySubject = new ConcurrentHashMap<>();
    private volatile int latestCalls;

    @BeforeEach
    void setUp() throws IOException {
        latestCalls = 0;
        registry = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        registry.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            try {
                if ("POST".equals(method) && path.matches("/subjects/[^/]+/versions")) {
                    String subject = path.split("/")[2];
                    String body = new String(exchange.getRequestBody().readAllBytes(),
                            StandardCharsets.UTF_8);
                    // the fake registry derives the schema text from the posted body
                    String schemaText = extractSchema(body);
                    latestBySubject.put(subject, schemaText);
                    respond(exchange, 200, "{\"id\":42}");
                } else if ("GET".equals(method)
                        && path.matches("/subjects/[^/]+/versions/latest")) {
                    latestCalls++;
                    String subject = path.split("/")[2];
                    String schemaText = latestBySubject.get(subject);
                    if (schemaText == null) {
                        respond(exchange, 404, "{\"error_code\":40401}");
                    } else {
                        respond(exchange, 200, "{\"id\":7,\"schema\":"
                                + quote(schemaText) + "}");
                    }
                } else {
                    respond(exchange, 404, "{}");
                }
            } finally {
                exchange.close();
            }
        });
        registry.start();
    }

    @AfterEach
    void tearDown() {
        registry.stop(0);
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + registry.getAddress().getPort();
    }

    @Test
    void registerSchemaInvalidatesSameSubjectLatestCache() {
        AvroSchemaRegistryClient client = new AvroSchemaRegistryClient(baseUrl(),
                Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofHours(1));
        Schema v1 = new Schema.Parser().parse(SCHEMA_V1);
        client.registerSchema("users-value", v1);

        Schema latestBefore = client.getLatestSchema("users-value").schema();
        assertEquals(1, latestCalls, "precondition: one latest fetch, then cached");

        // register v2: the cached v1 entry must be invalidated by the registration
        Schema v2 = new Schema.Parser().parse(SCHEMA_V2);
        client.registerSchema("users-value", v2);

        Schema latestAfter = client.getLatestSchema("users-value").schema();
        assertNotEquals(v1, latestAfter,
                "BS-5: post-register getLatestSchema must not serve the pre-registration cache entry");
        assertEquals(v2, latestAfter,
                "BS-5: post-register getLatestSchema must observe the newly registered latest");
        assertEquals(2, latestCalls, "BS-5: the invalidated entry forces a re-fetch");
    }

    @Test
    void expiredTtlEntryIsRefetched() throws Exception {
        AvroSchemaRegistryClient client = new AvroSchemaRegistryClient(baseUrl(),
                Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofMillis(80));
        client.registerSchema("users-value", new Schema.Parser().parse(SCHEMA_V1));
        client.getLatestSchema("users-value");
        assertEquals(1, latestCalls);

        Thread.sleep(150); // let the TTL window lapse

        client.getLatestSchema("users-value");
        assertEquals(2, latestCalls,
                "BS-5: an entry older than latestSchemaTtl must be re-fetched, not served forever");
    }

    @Test
    void nonPositiveLatestSchemaTtlFailsFast() {
        StreamAvroException ex = assertThrows(StreamAvroException.class,
                () -> new AvroSchemaRegistryClient(baseUrl(), Duration.ofSeconds(5),
                        Duration.ofSeconds(30), Duration.ZERO));
        assertTrue(ex.getMessage().contains("latest schema ttl"), ex.getMessage());
    }

    // ==================== fake registry helpers ====================

    private static String extractSchema(String body) {
        String key = "\"schema\":\"";
        int start = body.indexOf(key);
        if (start < 0) {
            return "";
        }
        start += key.length();
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '\\' && i + 1 < body.length()) {
                char next = body.charAt(++i);
                sb.append(next == '"' ? '"' : next == 'n' ? '\n' : next);
            } else if (c == '"') {
                break;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r") + "\"";
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/vnd.schemaregistry.v1+json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
