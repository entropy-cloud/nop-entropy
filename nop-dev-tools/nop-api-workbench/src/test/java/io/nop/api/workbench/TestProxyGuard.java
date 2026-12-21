/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.workbench.security.ProxyGuard;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestProxyGuard {
    private static final Set<String> NO_STATIC = Set.of();

    @Test
    void loopbackAllowedByDefaultOnly() {
        ProxyGuard guard = new ProxyGuard(null, true, 10);
        guard.checkTarget("http://127.0.0.1:8080/graphql");
        guard.checkTarget("http://localhost:8080/graphql");

        ProxyGuard strict = new ProxyGuard(NO_STATIC, true, 10);
        assertThrows(NopException.class, () -> strict.checkTarget("http://127.0.0.1:8080/graphql"));
    }

    @Test
    void internalAddressesAlwaysDenied() {
        ProxyGuard permissive = new ProxyGuard(Set.of("10.0.0.5", "169.254.1.1", "0.0.0.0"), true, 10);
        assertThrows(NopException.class, () -> permissive.checkTarget("http://10.0.0.5/nop"));
        assertThrows(NopException.class, () -> permissive.checkTarget("http://169.254.1.1/nop"));
        assertThrows(NopException.class, () -> permissive.checkTarget("http://0.0.0.0/nop"));
        // trusted internal host is still denied
        permissive.trustHost("10.0.0.6");
        assertThrows(NopException.class, () -> permissive.checkTarget("http://10.0.0.6/nop"));
    }

    @Test
    void ipv6UniqueLocalAlwaysDenied() throws Exception {
        // fc00::/7 unique-local addresses: JDK site-local (fec0::/10) misses them
        ProxyGuard permissive = new ProxyGuard(Set.of("fd12::1", "fc00::1"), true, 10);
        assertThrows(NopException.class, () -> permissive.checkTarget("http://[fd12::1]/nop"));
        assertThrows(NopException.class, () -> permissive.checkTarget("http://[fc00::1]/nop"));
        assertThrows(NopException.class, () -> permissive.checkTarget("http://[fdff::dead]/nop"));
    }

    @Test
    void cgnatSharedRangeAlwaysDenied() throws Exception {
        // 100.64.0.0/10 shared address space (CGNAT), e.g. Tailscale-like ranges
        ProxyGuard permissive = new ProxyGuard(Set.of("100.64.0.1", "100.127.255.255"), true, 10);
        assertThrows(NopException.class, () -> permissive.checkTarget("http://100.64.0.1/nop"));
        assertThrows(NopException.class, () -> permissive.checkTarget("http://100.127.255.255/nop"));
        // outside the /10: 100.128.0.0 and 100.63.255.255 are public
        ProxyGuard strict = new ProxyGuard(NO_STATIC, true, 10);
        strict.trustHost("100.128.0.1");
        assertThrows(NopException.class, () -> strict.checkTarget("http://100.63.255.254/nop"));
    }

    @Test
    void isInternalAddressCoversAuditRanges() throws Exception {
        assertTrue(ProxyGuard.isInternalAddress(InetAddress.getByName("fd00::1")));
        assertTrue(ProxyGuard.isInternalAddress(InetAddress.getByName("fc00::1")));
        assertTrue(ProxyGuard.isInternalAddress(InetAddress.getByName("fe80::1")));
        assertTrue(ProxyGuard.isInternalAddress(InetAddress.getByName("10.0.0.1")));
        assertTrue(ProxyGuard.isInternalAddress(InetAddress.getByName("100.64.0.1")));
        assertTrue(ProxyGuard.isInternalAddress(InetAddress.getByName("100.127.255.255")));
        assertFalse(ProxyGuard.isInternalAddress(InetAddress.getByName("100.128.0.1")));
        assertFalse(ProxyGuard.isInternalAddress(InetAddress.getByName("8.8.8.8")));
        assertFalse(ProxyGuard.isInternalAddress(InetAddress.getByName("2606:4700::1111")));
    }

    @Test
    void publicHostRequiresExplicitTrustOrAllowlist() {
        ProxyGuard guard = new ProxyGuard(NO_STATIC, true, 2);
        assertThrows(NopException.class, () -> guard.checkTarget("http://93.184.216.34/graphql"));

        assertTrue(guard.trustHost("93.184.216.34"));
        guard.checkTarget("http://93.184.216.34/graphql");

        ProxyGuard allowlisted = new ProxyGuard(Set.of("93.184.216.34"), true, 2);
        allowlisted.checkTarget("https://93.184.216.34/graphql");
    }

    @Test
    void trustExtensionDisabledBlocksRuntimeTrust() {
        ProxyGuard guard = new ProxyGuard(NO_STATIC, false, 2);
        assertThrows(NopException.class, () -> guard.trustHost("93.184.216.34"));
        assertThrows(NopException.class, () -> guard.checkTarget("http://93.184.216.34/graphql"));
    }

    @Test
    void trustLimitEnforced() {
        ProxyGuard guard = new ProxyGuard(NO_STATIC, true, 1);
        assertTrue(guard.trustHost("93.184.216.34"));
        assertThrows(NopException.class, () -> guard.trustHost("1.2.3.4"));
    }

    @Test
    void schemeAndHostValidation() throws Exception {
        ProxyGuard guard = new ProxyGuard(null, true, 10);
        assertThrows(NopException.class, () -> guard.checkTarget("ftp://127.0.0.1/x"));
        assertThrows(NopException.class, () -> guard.checkTarget("not-a-url"));
        assertThrows(NopException.class, () -> guard.checkTarget("http://no-such-host.invalid/x"));

        // literal public address resolves without DNS
        ProxyGuard trusted = new ProxyGuard(NO_STATIC, true, 10);
        trusted.trustHost("93.184.216.34");
        InetAddress[] resolved = trusted.checkTarget("http://93.184.216.34/x");
        assertTrue(resolved.length > 0);
    }

    @Test
    void redirectedHostIsReChecked() throws Exception {
        ProxyGuard guard = new ProxyGuard(null, true, 10);
        // target valid (loopback default), redirect hop validation is asserted
        // in the forwarder e2e test via a redirecting local server.
        assertArrayEquals(InetAddress.getAllByName("127.0.0.1"), guard.checkTarget("http://127.0.0.1:8080/x"));
    }
}
