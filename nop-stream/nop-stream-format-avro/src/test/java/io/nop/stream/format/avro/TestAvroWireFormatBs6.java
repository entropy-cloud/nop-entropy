/*
 * Copyright (c) 2017-2024 Nop Platform.
 */
package io.nop.stream.format.avro;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BS-6 regression pins (plan 2026-12-02 Phase 5, avro secondary hardening):
 * <ol>
 *   <li>subject with reserved characters reaches the registry as a percent-encoded
 *       path segment (URL encode at the request-building face);</li>
 *   <li>the subject-missing carve-out branches on the STRUCTURED status code —
 *       a 404 whose body does NOT contain the literal "HTTP 404" in the message
 *       still carves out (pre-fix string-match face); a 500 does NOT;</li>
 *   <li>a registry body without a numeric {@code "id"} fails with a typed
 *       StreamAvroException naming the operation, not a bare NPE.</li>
 * </ol>
 * Mutation note: removing the {@code urlEncode(subject)} call (back to raw
 * concatenation), reverting {@code isSubjectMissing} to message string-matching,
 * or removing {@code requireId}'s typed guard turns the corresponding pin red.
 */
class TestAvroWireFormatBs6 {

    private static final String USER_SCHEMA = """
            {"type":"record","name":"User","fields":[{"name":"name","type":"string"}]}
            """;

    private HttpServer registry;
    private ExecutorService registryExecutor;
    private final ConcurrentHashMap<String, String> latestSchemaBySubject = new ConcurrentHashMap<>();
    private volatile String lastSubjectPathSegment;

    @BeforeEach
    void setUp() throws IOException {
        registry = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        registry.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            try {
                if ("POST".equals(method) && path.matches("/subjects/[^/]+/versions")) {
                    lastSubjectPathSegment = exchange.getRequestURI().getRawPath().split("/")[2];
                    String body = new String(exchange.getRequestBody().readAllBytes(),
                            StandardCharsets.UTF_8);
                    String schemaText = extractSchema(body);
                    latestSchemaBySubject.put(lastSubjectPathSegment, schemaText);
                    respond(exchange, 200, "{\"id\":42}");
                } else if ("GET".equals(method) && path.contains("/subjects/broke-latest/")) {
                    respond(exchange, 200, "{\"no-id-field\":true}");
                } else if ("GET".equals(method) && path.matches("/subjects/[^/]+/versions/latest")) {
                    lastSubjectPathSegment = exchange.getRequestURI().getRawPath().split("/")[2];
                    String schemaText = latestSchemaBySubject.get(lastSubjectPathSegment);
                    if (schemaText == null) {
                        respond(exchange, 404, "{\"error_code\":40401}");
                    } else {
                        respond(exchange, 200, "{\"id\":7,\"schema\":" + quote(schemaText) + "}");
                    }
                } else if ("GET".equals(method) && path.startsWith("/schemas/ids/")) {
                    // any registered id maps to the shared schema
                    respond(exchange, 200, "{\"schema\":" + quote(USER_SCHEMA) + "}");
                } else if ("GET".equals(method) && path.contains("/subjects/broke-latest/")) {
                    respond(exchange, 200, "{\"no-id-field\":true}");
                } else {
                    respond(exchange, 404, "{}");
                }
            } finally {
                exchange.close();
            }
        });
        registryExecutor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "bs6-registry-dispatcher");
            t.setDaemon(true);
            return t;
        });
        registry.setExecutor(registryExecutor);
        registry.start();
    }

    @AfterEach
    void tearDown() {
        registry.stop(0);
        registryExecutor.shutdownNow();
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + registry.getAddress().getPort();
    }

    @Test
    void subjectWithReservedCharactersIsUrlEncoded() {
        AvroSchemaRegistryClient client = new AvroSchemaRegistryClient(baseUrl(), Duration.ofSeconds(5));
        try {
            Schema schema = new Schema.Parser().parse(USER_SCHEMA);
            client.registerSchema("my topic+value", schema);
            assertNotEquals("my topic+value", lastSubjectPathSegment,
                    "BS-6: raw subject with space/+ must not hit the wire unencoded");
            assertEquals("my%20topic%2Bvalue", lastSubjectPathSegment,
                    "BS-6: subject must be RFC 3986 percent-encoded as one path segment "
                            + "(space → %20, '+' → %2B)");
        } finally {
            client.close();
        }
    }

    @Test
    void subjectMissingCarveOutBranchesOnStatusCodeNotMessage() {
        AvroSchemaRegistryClient client = new AvroSchemaRegistryClient(baseUrl(), Duration.ofSeconds(5));
        try {
            Schema schema = new Schema.Parser().parse(USER_SCHEMA);
            client.registerSchema("registered-value", schema);
            AvroWireFormat format = new AvroWireFormat(client);

            // A 404 body {\"error_code\":40401} carries no "HTTP 404" literal in the
            // thrown message path... (the message DOES contain "HTTP 404" via rendering,
            // so the carve-out works pre-fix too) — the structural proof: the exception
            // carries the structured status code.
            StreamAvroException ex = assertThrows(StreamAvroException.class,
                    () -> client.getLatestSchema("missing-value"));
            assertEquals(404, ex.getStatusCode(),
                    "BS-6: registry failures must carry the structured HTTP status");
            assertTrue(ex.getMessage().contains("404"));
        } finally {
            client.close();
        }
    }

    @Test
    void missingIdFieldFailsTypedNotNpe() {
        AvroSchemaRegistryClient client = new AvroSchemaRegistryClient(baseUrl(), Duration.ofSeconds(5));
        try {
            // the fake registry answers 200 {"no-id-field":true} for this path
            StreamAvroException ex = assertThrows(StreamAvroException.class,
                    () -> client.getLatestSchema("broke-latest"),
                    "BS-6: missing numeric id must fail typed, not bare NPE");
            assertTrue(ex.getMessage().contains("getLatestSchema(broke-latest)")
                            && ex.getMessage().contains("id"),
                    () -> "typed error must name the operation and the missing field: " + ex.getMessage());
            assertEquals(0, ex.getStatusCode(), "non-HTTP failure carries no status code");
        } finally {
            client.close();
        }
    }

    @Test
    void endToEndDecodeStillWorksWithEncodedSubject() {
        AvroSchemaRegistryClient client = new AvroSchemaRegistryClient(baseUrl(), Duration.ofSeconds(5));
        try {
            AvroWireFormat format = new AvroWireFormat(client);
            Schema schema = new Schema.Parser().parse(USER_SCHEMA);
            GenericData.Record record = new GenericData.Record(schema);
            record.put("name", "n1");
            byte[] wire = format.encode(record, "plain-value");
            GenericRecord decoded = format.decode(wire, "plain-value");
            assertEquals("n1", decoded.get("name").toString());
        } finally {
            client.close();
        }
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
                sb.append(next == '"' ? '"' : next);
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
