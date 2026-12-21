/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench.security;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.workbench.ApiWorkbenchErrors;
import io.nop.api.core.exceptions.ErrorCode;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SSRF guard for the workbench proxy (design decision D-07):
 *
 * - Non-loopback internal addresses (site-local / link-local / any-local) are
 *   always denied; this layer cannot be turned off by configuration.
 * - Loopback targets are allowed only when explicitly listed in the static
 *   allowed-host set (localhost / 127.0.0.1 / ::1 by default).
 * - Public targets are allowed only when listed in the static allowed-host set
 *   or in the runtime trusted set (memory-only, bounded by a limit; the whole
 *   trust mechanism can be disabled).
 */
public class ProxyGuard {
    public static final Set<String> DEFAULT_ALLOWED_HOSTS =
            Set.of("localhost", "127.0.0.1", "::1");

    private final Set<String> allowedHosts;
    private final boolean trustExtensionEnabled;
    private final int trustedHostLimit;
    private final Set<String> trustedHosts = ConcurrentHashMap.newKeySet();

    public ProxyGuard(Set<String> allowedHosts, boolean trustExtensionEnabled, int trustedHostLimit) {
        this.allowedHosts = allowedHosts == null ? DEFAULT_ALLOWED_HOSTS : allowedHosts;
        this.trustExtensionEnabled = trustExtensionEnabled;
        this.trustedHostLimit = trustedHostLimit;
    }

    public Set<String> getTrustedHosts() {
        return Collections.unmodifiableSet(trustedHosts);
    }

    /**
     * Explicitly trusts a host at runtime. Fails when the trust mechanism is
     * disabled or the runtime limit is exhausted.
     */
    public boolean trustHost(String host) {
        if (!trustExtensionEnabled)
            throw new NopException(ApiWorkbenchErrors.ERR_API_WORKBENCH_TRUST_DISABLED);

        String normalized = normalizeHost(host);
        if (trustedHosts.contains(normalized))
            return true;
        if (trustedHosts.size() >= trustedHostLimit)
            throw new NopException(ApiWorkbenchErrors.ERR_API_WORKBENCH_TRUST_LIMIT_REACHED);
        return trustedHosts.add(normalized);
    }

    /**
     * Validates a target URL and resolves it. Enforces scheme restrictions and
     * the three-layer host policy. Returns the resolved addresses so the caller
     * can pin the request to a vetted address if needed.
     */
    public InetAddress[] checkTarget(String target) {
        URI uri;
        try {
            uri = URI.create(target == null ? "" : target.trim());
        } catch (IllegalArgumentException e) {
            throw new NopException(ApiWorkbenchErrors.ERR_API_WORKBENCH_PROXY_INVALID_TARGET)
                    .param(ApiWorkbenchErrors.ARG_DETAIL, "unparsable url");
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme))
            throw new NopException(ApiWorkbenchErrors.ERR_API_WORKBENCH_PROXY_INVALID_TARGET)
                    .param(ApiWorkbenchErrors.ARG_DETAIL, "only http/https schemes are allowed");

        String host = uri.getHost();
        if (host == null || host.isEmpty())
            throw new NopException(ApiWorkbenchErrors.ERR_API_WORKBENCH_PROXY_INVALID_TARGET)
                    .param(ApiWorkbenchErrors.ARG_DETAIL, "missing host");

        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new NopException(ApiWorkbenchErrors.ERR_API_WORKBENCH_PROXY_INVALID_TARGET)
                    .param(ApiWorkbenchErrors.ARG_DETAIL, "host cannot be resolved");
        }

        boolean listedHost = allowedHosts.contains(normalizeHost(host))
                || trustedHosts.contains(normalizeHost(host));

        for (InetAddress address : addresses) {
            if (address.isLoopbackAddress()) {
                // loopback is internal, but is the explicit default of the static
                // allowed set: it must be listed to pass.
                if (!listedHost)
                    throw deny(ApiWorkbenchErrors.ERR_API_WORKBENCH_PROXY_TARGET_DENIED, host);
            } else if (address.isSiteLocalAddress() || address.isLinkLocalAddress()
                    || address.isAnyLocalAddress() || address.isMulticastAddress()) {
                // non-loopback internal addresses are always denied; trusted or
                // explicitly allowed hosts make no difference here.
                throw deny(ApiWorkbenchErrors.ERR_API_WORKBENCH_PROXY_INTERNAL_DENIED, host);
            }
        }

        if (!listedHost)
            throw deny(ApiWorkbenchErrors.ERR_API_WORKBENCH_PROXY_TARGET_DENIED, host);

        return addresses;
    }

    private static NopException deny(ErrorCode err, String host) {
        return new NopException(err).param(ApiWorkbenchErrors.ARG_HOST, host);
    }

    static String normalizeHost(String host) {
        return host == null ? "" : host.trim().toLowerCase(Locale.ROOT);
    }
}
