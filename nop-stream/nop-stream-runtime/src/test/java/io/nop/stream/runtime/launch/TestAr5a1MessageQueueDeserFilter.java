/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.launch;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2597-AR-5(a1) regression pin (plan 2026-12-02 Phase 1 / REG-6 debt): the
 * {@code nop_stream_msg_queue} deserialization face keeps its strict
 * allow-list — a non-whitelisted class is REJECTED typed
 * ({@link java.io.InvalidClassException} wrapped in the service's failure),
 * while baseline envelope classes still round-trip.
 *
 * <p>Pre-fix the poller deserialized attacker-controlled payloads with bare
 * {@code ObjectInputStream.readObject()} — a deserialization-RCE face on the
 * JobCoordinator/TaskManager pollers. The pin asserts the EXISTING whitelist
 * behavior (it adds no product code); the proxy-descriptor face stays with
 * plan 2597 Phase 4.
 */
class TestAr5a1MessageQueueDeserFilter {

    @Test
    void rejectionNamesTheAllowListContract() throws Exception {
        byte[] bytes = serialize(new com.example.stream.reg5.ForeignGadgetPayload());
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> javaDeserialize(bytes));
        Throwable cause = deepestCause(ex);
        assertTrue(cause instanceof java.io.InvalidClassException,
                "the rejection must be the typed JEP-290-style InvalidClassException, got: " + cause);
        assertTrue(String.valueOf(cause).contains("not on the message-queue deserialization allow-list"),
                "the rejection must cite the AR-5a1 allow-list contract: " + cause);
        assertTrue(String.valueOf(cause).contains(com.example.stream.reg5.ForeignGadgetPayload.class.getName()),
                "the rejection must name the offending class: " + cause);
    }

    @Test
    void baselineEnvelopeClassesStillRoundTrip() throws Exception {
        byte[] bytes = serialize(List.of("a", "b"));
        Object result = javaDeserialize(bytes);
        assertEquals(List.of("a", "b"), result,
                "JDK-basics envelope payloads (java.util.) must still deserialize");
    }

    /**
     * DESER-FILTER-C pin (plan 2026-12-02 Phase 4): a dynamic-proxy descriptor
     * previously bypassed the allow-list because the default
     * {@code resolveProxyClass} never routes through {@code resolveClass}. The
     * proxy's interfaces now go through the same verdict — a non-whitelisted
     * interface must be rejected typed.
     */
    @Test
    void dynamicProxyWithForeignInterfaceIsRejected() throws Exception {
        Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class[]{com.example.stream.reg5.ForeignProxyIface.class},
                (java.io.Serializable & java.lang.reflect.InvocationHandler) (p, m, a) -> null);
        byte[] bytes = serialize(proxy);
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> javaDeserialize(bytes));
        Throwable cause = deepestCause(ex);
        assertTrue(cause instanceof java.io.InvalidClassException,
                "the proxy rejection must be the typed InvalidClassException, got: " + cause);
        assertTrue(String.valueOf(cause).contains(com.example.stream.reg5.ForeignProxyIface.class.getName()),
                "the rejection must name the offending proxy interface: " + cause);
    }

    /**
     * DESER-FILTER-C pin: array descriptors are verdicted by their COMPONENT
     * type — an array of a non-whitelisted class must be rejected, not waved
     * through as "descriptor carries no gadget".
     */
    @Test
    void arrayOfForeignClassIsRejectedByComponent() throws Exception {
        byte[] bytes = serialize(new com.example.stream.reg5.ForeignGadgetPayload[]{
                new com.example.stream.reg5.ForeignGadgetPayload()});
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> javaDeserialize(bytes));
        Throwable cause = deepestCause(ex);
        assertTrue(cause instanceof java.io.InvalidClassException,
                "the array-component rejection must be the typed InvalidClassException, got: " + cause);
        assertTrue(String.valueOf(cause).contains(com.example.stream.reg5.ForeignGadgetPayload.class.getName()),
                "the rejection must name the offending component class: " + cause);
    }

    /**
     * DESER-FILTER-C pin: arrays of allowed component types still round-trip.
     */
    @Test
    void arrayOfAllowedComponentStillRoundTrips() throws Exception {
        byte[] bytes = serialize(new String[]{"a", "b"});
        Object result = javaDeserialize(bytes);
        assertTrue(result instanceof String[] && java.util.Arrays.equals((String[]) result, new String[]{"a", "b"}),
                "arrays of allowed component types must still deserialize, got: " + result);
    }

    // ==================== helpers ====================

    /** Reflection seam: javaDeserialize is private static (production entry of the poller). */
    private static Object javaDeserialize(byte[] bytes) throws Exception {
        Method m = PollingJdbcMessageService.class.getDeclaredMethod("javaDeserialize", byte[].class);
        m.setAccessible(true);
        try {
            return m.invoke(null, (Object) bytes);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable t = e.getCause();
            if (t instanceof RuntimeException) {
                throw (RuntimeException) t;
            }
            throw e;
        }
    }

    private static byte[] serialize(Object o) throws Exception {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(o);
            return baos.toByteArray();
        }
    }

    private static Throwable deepestCause(Throwable t) {
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t;
    }
}
