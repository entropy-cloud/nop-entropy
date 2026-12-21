/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench.security;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.workbench.ApiWorkbenchConfigs;
import io.nop.api.workbench.ApiWorkbenchErrors;
import io.nop.commons.util.StringHelper;
import jakarta.inject.Inject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Forwards a debug request to a vetted target (design D-05):
 *
 * - Request headers pass through an allowlist only (Content-Type / Accept /
 *   x-access-token / Authorization / X- prefixed); Host is rewritten from the
 *   target URL; hop-by-hop headers and Cookie are never forwarded.
 * - Redirects are followed manually (up to 3 hops) so every hop is re-validated
 *   by the {@link ProxyGuard} (invariant: each resolved target passes the guard).
 * - Response bodies are capped by {@code nop.api-workbench.proxy.max-response-bytes}.
 */
public class ApiWorkbenchProxy {
    public static final Set<String> ALLOWED_REQUEST_HEADERS = Set.of(
            "content-type", "accept", "x-access-token", "authorization");

    public static final Set<String> DROPPED_RESPONSE_HEADERS = Set.of(
            "connection", "keep-alive", "transfer-encoding", "content-length");

    private static final int MAX_REDIRECTS = 3;
    private static final Set<String> ALLOWED_METHODS = Set.of(
            "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");

    private final ProxyGuard guard;

    public ApiWorkbenchProxy(ProxyGuard guard) {
        this.guard = guard;
    }

    public ProxyResult forward(String target, String method, Map<String, List<String>> headers, byte[] body) {
        String currentUrl = target;
        int redirects = 0;
        while (true) {
            // addresses returned here are pinned into fetchOnce to close the
            // DNS rebinding TOCTOU window (design invariant 2).
            InetAddress[] vetted = guard.checkTarget(currentUrl);

            ForwardStep step;
            try {
                step = fetchOnce(currentUrl, method, headers, body, vetted);
            } catch (NopException e) {
                throw e;
            } catch (IOException | RuntimeException e) {
                throw new NopException(ApiWorkbenchErrors.ERR_API_WORKBENCH_PROXY_REQUEST_FAILED)
                        .param(ApiWorkbenchErrors.ARG_DETAIL, e.toString());
            }
            if (step.redirectLocation() == null)
                return step.result();

            if (++redirects > MAX_REDIRECTS)
                throw new NopException(ApiWorkbenchErrors.ERR_API_WORKBENCH_PROXY_INVALID_TARGET)
                        .param(ApiWorkbenchErrors.ARG_DETAIL, "too many redirects");

            try {
                URI base = URI.create(currentUrl);
                currentUrl = base.resolve(step.redirectLocation()).toString();
            } catch (IllegalArgumentException e) {
                throw new NopException(ApiWorkbenchErrors.ERR_API_WORKBENCH_PROXY_REQUEST_FAILED)
                        .param(ApiWorkbenchErrors.ARG_DETAIL, "invalid redirect location");
            }
        }
    }

    private ForwardStep fetchOnce(String url, String method, Map<String, List<String>> headers,
                                  byte[] body, InetAddress[] vetted) throws IOException {
        String upperMethod = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
        if (!ALLOWED_METHODS.contains(upperMethod))
            throw new NopException(ApiWorkbenchErrors.ERR_API_WORKBENCH_PROXY_INVALID_TARGET)
                    .param(ApiWorkbenchErrors.ARG_DETAIL, "unsupported method");

        URI uri = URI.create(url);
        // DNS pinning: for plain http we connect straight to the vetted address
        // and rewrite the Host header, so the socket cannot be re-bound to a
        // different address between checkTarget and connect. https keeps
        // hostname semantics for TLS/SNI and instead re-verifies the DNS
        // resolution right before the request (double-check; residual window
        // documented in the security audit).
        String effectiveUrl = url;
        String originalHost = uri.getHost();
        String pinnedHost = null;
        if (vetted != null && vetted.length > 0 && "http".equals(uri.getScheme())) {
            pinnedHost = vetted[0].getHostAddress();
            if (pinnedHost != null && pinnedHost.contains(":"))
                pinnedHost = "[" + pinnedHost + "]";
            int port = uri.getPort();
            effectiveUrl = uri.getScheme() + "://" + pinnedHost
                    + (port > 0 ? ":" + port : "") + uri.getRawPath()
                    + (uri.getRawQuery() != null ? "?" + uri.getRawQuery() : "");
        } else if (vetted != null && vetted.length > 0 && "https".equals(uri.getScheme())) {
            // re-check immediately before the request to shrink the TOCTOU window
            guard.checkTarget(url);
        }

        HttpURLConnection conn = open(effectiveUrl, upperMethod);
        if (pinnedHost != null) {
            int port = uri.getPort();
            String hostHeader = originalHost + (port > 0 ? ":" + port : "");
            conn.setRequestProperty("Host", hostHeader);
        }
        for (Map.Entry<String, List<String>> entry : filterRequestHeaders(headers).entrySet()) {
            for (String value : entry.getValue())
                conn.addRequestProperty(entry.getKey(), value);
        }

        if (body != null && body.length > 0 && !"GET".equals(upperMethod) && !"HEAD".equals(upperMethod)) {
            conn.setDoOutput(true);
            conn.getOutputStream().write(body);
        }

        int status = conn.getResponseCode();
        if (status >= 300 && status < 400) {
            String location = conn.getHeaderField("Location");
            if (!StringHelper.isEmpty(location)) {
                // release the connection without reading the (unused) body
                try {
                    InputStream sink = conn.getInputStream();
                    byte[] buf = new byte[4096];
                    while (sink.read(buf) > 0) {
                        // drain up to stream end
                    }
                    sink.close();
                } catch (IOException ignored) {
                    conn.disconnect();
                }
                return new ForwardStep(location, null);
            }
        }

        return new ForwardStep(null, readResult(conn, status));
    }

    private HttpURLConnection open(String url, String method) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
        conn.setRequestMethod(method);
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(getTimeoutMs());
        conn.setReadTimeout(getTimeoutMs());
        return conn;
    }

    private ProxyResult readResult(HttpURLConnection conn, int status) throws IOException {
        Map<String, List<String>> responseHeaders = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : conn.getHeaderFields().entrySet()) {
            String name = entry.getKey() == null ? "" : normalizeHeader(entry.getKey());
            if (name.isEmpty() || DROPPED_RESPONSE_HEADERS.contains(name))
                continue;
            responseHeaders.put(entry.getKey(), entry.getValue());
        }

        int maxBytes = getMaxResponseBytes();
        InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        byte[] body;
        if (in == null) {
            body = new byte[0];
        } else {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            int total = 0;
            try (in) {
                while ((read = in.read(chunk)) >= 0) {
                    total += read;
                    if (total > maxBytes)
                        throw new NopException(ApiWorkbenchErrors.ERR_API_WORKBENCH_PROXY_RESPONSE_TOO_LARGE);
                    buf.write(chunk, 0, read);
                }
            }
            body = buf.toByteArray();
        }

        return new ProxyResult(status, responseHeaders, body);
    }

    public static Map<String, List<String>> filterRequestHeaders(Map<String, List<String>> headers) {
        Map<String, List<String>> ret = new LinkedHashMap<>();
        if (headers == null)
            return ret;
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            String name = normalizeHeader(entry.getKey());
            if (name.isEmpty())
                continue;
            if (!ALLOWED_REQUEST_HEADERS.contains(name) && !name.startsWith("x-"))
                continue;
            List<String> values = entry.getValue();
            List<String> safeValues = new ArrayList<>();
            if (values != null) {
                for (String value : values) {
                    if (value == null)
                        continue;
                    if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0)
                        continue; // reject header injection attempts in values
                    safeValues.add(value);
                }
            }
            if (safeValues.isEmpty())
                continue;
            ret.put(name, safeValues);
        }
        return ret;
    }

    public static String normalizeHeader(String name) {
        String normalized = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        // reject CR/LF header injection attempts early
        if (normalized.indexOf('\n') >= 0 || normalized.indexOf('\r') >= 0)
            return "";
        return normalized;
    }

    int getTimeoutMs() {
        return AppConfig.getConfigProvider().getConfigValue(
                "nop.api-workbench.proxy.timeout-ms", 30000);
    }

    int getMaxResponseBytes() {
        return AppConfig.getConfigProvider().getConfigValue(
                "nop.api-workbench.proxy.max-response-bytes", 10 * 1024 * 1024);
    }

    private record ForwardStep(String redirectLocation, ProxyResult result) {
    }

    public record ProxyResult(int status, Map<String, List<String>> headers, byte[] body) {
    }
}
