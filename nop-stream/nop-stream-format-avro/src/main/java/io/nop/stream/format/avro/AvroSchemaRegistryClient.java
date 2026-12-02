/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.stream.format.avro;

import io.nop.core.lang.json.JsonTool;

import org.apache.avro.Schema;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * WI18 (plan 2341): minimal REST client for an external Confluent-compatible Schema
 * Registry — the registry service itself is NOT bundled (roadmap ruling: 不内置
 * registry 服务). Uses only the JDK HttpClient; zero Confluent dependency.
 *
 * <p>Endpoints used (Confluent Registry REST API):
 * <ul>
 *   <li>{@code POST /subjects/{subject}/versions} — register schema, returns {"id": N}</li>
 *   <li>{@code GET /subjects/{subject}/versions/latest} — {"id": N, "schema": "..."}</li>
 *   <li>{@code GET /schemas/ids/{id}} — {"schema": "..."}</li>
 * </ul>
 *
 * <p>Thread-safe; per-id and per-subject latest schema lookups are cached.
 *
 * <p>Plan 2511 C2-002 (adjudication ③, R03 lock-heavy-work-out-of-lock projection):
 * every {@link HttpRequest} carries a request-level {@code .timeout()} (default 10s,
 * constructor-injected {@link Duration} — the client never reads global config), so a
 * hung registry fails typed instead of blocking the task thread forever; and schema
 * fetches run OUTSIDE the ConcurrentHashMap bin locks (get → miss → fetch →
 * {@code putIfAbsent} idempotent backfill) — HTTP I/O must never stay inside a CHM
 * mapping function.
 *
 * <p>CRA 8.43 R4-03 W-02 (MA-10, adjudication B.1): reader-schema lookup failures
 * feed a NEGATIVE CACHE (subject → failure expiry). While the entry is fresh the
 * caller (AvroWireFormat) falls back to the writer schema WITHOUT hitting the
 * registry — the per-record failure-call amplification during a registry outage is
 * bounded to one probe per TTL window. Convention key
 * {@code nop.stream.avro.reader-schema-fallback-ttl} (default 30s; production wiring
 * is a constructor-injected {@link Duration} — the client never reads global config;
 * WI18 reserved, same form as registry-request-timeout). {@code <= 0} TTL fails fast
 * at construction (2511-③ parameter discipline).
 *
 * <p>CRA 8.43 R4-03 W-03 (MA-11, adjudication B.2): the client is
 * {@link AutoCloseable} — {@link #close()} shuts the JDK {@link HttpClient}
 * (selector thread + connection pool). The CONSTRUCTOR owns the client's lifecycle:
 * the assembling side (job assembly / test host; WI18 connector wiring later) is
 * responsible for closing it at the lifecycle end.
 */
public class AvroSchemaRegistryClient implements AutoCloseable {

    /** Default request-level timeout when not injected (same order as connectTimeout). */
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(10);

    /**
     * CRA 8.43 R4-03 W-02: default negative-cache window for reader-schema lookup
     * failures (convention key
     * {@code nop.stream.avro.reader-schema-fallback-ttl}) — backoff收益 and
     * recovery-probe latency midpoint per adjudication B.1.
     */
    public static final Duration DEFAULT_READER_SCHEMA_FALLBACK_TTL = Duration.ofSeconds(30);

    /**
     * BS-5 (plan 2026-12-02 Phase 4): default freshness window for the
     * subject-latest schema cache (convention key
     * {@code nop.stream.avro.latest-schema-ttl}, constructor-injected like the
     * other Duration knobs — the client never reads global config). Before this
     * fix {@code getLatestSchema} cached FOREVER, so an external schema
     * evolution was never observed by a long-lived task.
     */
    public static final Duration DEFAULT_LATEST_SCHEMA_TTL = Duration.ofSeconds(30);

    private final HttpClient http;
    private final String baseUrl;
    private final Duration requestTimeout;
    private final Duration readerSchemaFallbackTtl;
    private final Duration latestSchemaTtl;
    private final Map<Integer, Schema> schemaByIdCache = new ConcurrentHashMap<>();
    private final Map<String, CachedSchema> latestBySubject = new ConcurrentHashMap<>();

    /**
     * CRA 8.43 R4-03 W-02: negative cache of reader-schema lookup failures
     * (subject → failure expiry epoch millis). The ENTRY set is the S4 seam.
     */
    private final ConcurrentHashMap<String, Long> readerSchemaFailures = new ConcurrentHashMap<>();

    /** CRA 8.43 R4-03 W-03: idempotent-close guard (caller discipline backstop). */
    private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();

    /** id + parsed schema for a subject's latest version, with fetch timestamp (BS-5 TTL). */
    record CachedSchema(int id, Schema schema, long fetchedAtMillis) {
    }

    public AvroSchemaRegistryClient(String baseUrl) {
        this(baseUrl, DEFAULT_REQUEST_TIMEOUT, DEFAULT_READER_SCHEMA_FALLBACK_TTL);
    }

    public AvroSchemaRegistryClient(String baseUrl, Duration requestTimeout) {
        this(baseUrl, requestTimeout, DEFAULT_READER_SCHEMA_FALLBACK_TTL);
    }

    public AvroSchemaRegistryClient(String baseUrl, Duration requestTimeout,
                                    Duration readerSchemaFallbackTtl) {
        this(baseUrl, requestTimeout, readerSchemaFallbackTtl, DEFAULT_LATEST_SCHEMA_TTL);
    }

    /**
     * BS-5 full constructor: request timeout + reader-schema negative-cache TTL
     * + subject-latest schema cache TTL, all constructor-injected (the client
     * never reads global config). Non-positive TTLs fail fast.
     */
    public AvroSchemaRegistryClient(String baseUrl, Duration requestTimeout,
                                    Duration readerSchemaFallbackTtl, Duration latestSchemaTtl) {
        if (baseUrl == null || baseUrl.isEmpty()) {
            throw new StreamAvroException("registry baseUrl must not be empty");
        }
        if (requestTimeout == null || requestTimeout.isZero() || requestTimeout.isNegative()) {
            throw new StreamAvroException("registry request timeout must be positive, got: "
                    + requestTimeout);
        }
        if (readerSchemaFallbackTtl == null || readerSchemaFallbackTtl.isZero()
                || readerSchemaFallbackTtl.isNegative()) {
            throw new StreamAvroException("reader schema fallback ttl must be positive, got: "
                    + readerSchemaFallbackTtl
                    + " (convention key nop.stream.avro.reader-schema-fallback-ttl)");
        }
        if (latestSchemaTtl == null || latestSchemaTtl.isZero() || latestSchemaTtl.isNegative()) {
            throw new StreamAvroException("latest schema ttl must be positive, got: "
                    + latestSchemaTtl
                    + " (convention key nop.stream.avro.latest-schema-ttl)");
        }
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.requestTimeout = requestTimeout;
        this.readerSchemaFallbackTtl = readerSchemaFallbackTtl;
        this.latestSchemaTtl = latestSchemaTtl;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    /**
     * CRA 8.43 R4-03 W-02: whether {@code subject} sits in the negative cache
     * with a still-fresh expiry (the caller falls back to the writer schema
     * WITHOUT a registry call while fresh).
     */
    public boolean isReaderSchemaFailureCached(String subject) {
        Long expiry = readerSchemaFailures.get(subject);
        return expiry != null && expiry > System.currentTimeMillis();
    }

    /** CRA 8.43 R4-03 W-02: record a reader-schema lookup failure for {@code subject} (arms the TTL window). */
    public void markReaderSchemaFailure(String subject) {
        readerSchemaFailures.put(subject,
                System.currentTimeMillis() + readerSchemaFallbackTtl.toMillis());
    }

    /** CRA 8.43 R4-03 W-02: a successful latest-schema lookup clears the negative-cache entry (evolution reads recover). */
    public void clearReaderSchemaFailure(String subject) {
        readerSchemaFailures.remove(subject);
    }

    /**
     * CRA 8.43 R4-03 W-03 (MA-11, adjudication B.2): shuts the JDK HttpClient's
     * selector thread and connection pool. Idempotent (double close is a
     * no-op). The constructor-side owner of this client MUST call this at the
     * lifecycle end — the returned {@code AvroWireFormat} factory closures
     * keep the wire-format (and this client) alive otherwise.
     */
    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            http.close();
        }
    }

    /**
     * Registers the schema (idempotent server-side); returns the assigned schema id.
     *
     * <p>BS-5 (plan 2026-12-02 Phase 4): a successful registration invalidates
     * this client's subject-latest cache entry and clears the reader-schema
     * negative cache — the registered version IS the new subject latest, so a
     * subsequent {@link #getLatestSchema(subject)} must re-fetch instead of
     * serving the pre-registration schema (the permanent-stale face).
     */
    public int registerSchema(String subject, Schema schema) {
        String body = "{\"schema\":"
                + JsonTool.stringify(schema.toString()) + "}";
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/subjects/" + urlEncode(subject) + "/versions"))
                .header("Content-Type", "application/vnd.schemaregistry.v1+json")
                .timeout(requestTimeout)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        Map<?, ?> resp = postJson(request);
        int id = requireId(resp, "registerSchema(" + subject + ")");
        // BS-5: the registered version IS the new subject latest.
        latestBySubject.remove(subject);
        readerSchemaFailures.remove(subject);
        return id;
    }

    /**
     * BS-6: percent-encodes a subject as a single RFC 3986 path segment. Confluent
     * topic-name-strategy subjects ({@code <topic>-value}) are already URL-safe,
     * but a raw subject containing spaces / {@code +} / non-ASCII previously
     * produced an invalid {@code URI.create} (IllegalArgumentException), a
     * misrouted request, or an ambiguous {@code +}-for-space collision.
     * Unreserved characters (ALPHA / DIGIT / {@code - _ . ~}) pass through.
     */
    private static String urlEncode(String subject) {
        StringBuilder sb = new StringBuilder(subject.length());
        for (byte b : subject.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xFF);
            if (Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.' || c == '~') {
                sb.append(c);
            } else {
                sb.append('%').append(String.format("%02X", b));
            }
        }
        return sb.toString();
    }

    /**
     * BS-6: extracts the schema-id field typed — a body without a numeric
     * {@code "id"} fails with a message carrying the operation context instead
     * of a bare NPE at the unboxing site.
     */
    private static int requireId(Map<?, ?> resp, String operation) {
        Object id = resp.get("id");
        if (!(id instanceof Number n)) {
            throw new StreamAvroException(operation + ": registry response missing numeric \"id\" field: " + resp);
        }
        return n.intValue();
    }

    /**
     * Cached schema lookup by registry id. The HTTP fetch runs OUTSIDE any CHM bin
     * lock (get → miss → fetch → putIfAbsent idempotent backfill): a hung registry
     * delays only the fetching thread up to the request timeout, never poisons the
     * cache's bin locks for concurrent lookups of other ids.
     */
    public Schema getSchemaById(int id) {
        Schema cached = schemaByIdCache.get(id);
        if (cached != null) {
            return cached;
        }
        Schema fetched = fetchSchemaById(id);
        Schema race = schemaByIdCache.putIfAbsent(id, fetched);
        return race != null ? race : fetched;
    }

    /**
     * Cached latest schema + id for a subject, re-fetched when the cached entry
     * is older than {@code latestSchemaTtl} (BS-5 — the previous
     * permanent-cache face never observed external schema evolution).
     */
    public CachedSchema getLatestSchema(String subject) {
        CachedSchema cached = latestBySubject.get(subject);
        if (cached != null
                && System.currentTimeMillis() - cached.fetchedAtMillis() < latestSchemaTtl.toMillis()) {
            return cached;
        }
        Map<?, ?> resp = getJson("/subjects/" + urlEncode(subject) + "/versions/latest");
        int id = requireId(resp, "getLatestSchema(" + subject + ")");
        String schemaText = String.valueOf(resp.get("schema"));
        Schema schema = parseSchema(schemaText);
        CachedSchema cachedSchema = new CachedSchema(id, schema, System.currentTimeMillis());
        latestBySubject.put(subject, cachedSchema);
        schemaByIdCache.put(id, schema);
        return cachedSchema;
    }

    private Schema fetchSchemaById(int id) {
        Map<?, ?> resp = getJson("/schemas/ids/" + id);
        return parseSchema(String.valueOf(resp.get("schema")));
    }

    private Schema parseSchema(String schemaText) {
        try {
            return new Schema.Parser().parse(schemaText);
        } catch (Exception e) {
            throw new StreamAvroException("invalid Avro schema: " + e.getMessage(), e);
        }
    }

    private Map<?, ?> getJson(String path) {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .header("Accept", "application/vnd.schemaregistry.v1+json")
                .timeout(requestTimeout)
                .GET().build();
        return readJsonResponse(request);
    }

    private Map<?, ?> postJson(HttpRequest request) {
        return readJsonResponse(request);
    }

    private Map<?, ?> readJsonResponse(HttpRequest request) {
        HttpResponse<String> resp;
        try {
            resp = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (java.io.IOException e) {
            throw new StreamAvroException("Schema Registry request to " + request.uri()
                    + " failed: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StreamAvroException("Schema Registry request interrupted", e);
        }
        int status = resp.statusCode();
        if (status != 200) {
            // BS-6: carry the status code STRUCTURED so callers can branch on it
            // (e.g. AvroWireFormat's subject-missing 404 carve-out) instead of
            // string-matching the rendered message.
            throw new StreamAvroException("Schema Registry request to " + request.uri()
                    + " failed: HTTP " + status + " " + resp.body())
                    .withStatusCode(status);
        }
        return JsonTool.parseBeanFromText(resp.body(), Map.class);
    }
}
