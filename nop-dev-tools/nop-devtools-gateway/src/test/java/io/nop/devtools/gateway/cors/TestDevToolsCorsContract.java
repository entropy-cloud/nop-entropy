/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.cors;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * nop-id 只允许作为入站请求关联键，不得暴露为响应头；响应暴露面仅为 traceparent/nop-server-seq。
 */
class TestDevToolsCorsContract {
    @Test
    void exposeListDoesNotAdvertiseRequestCausalKey() {
        assertEquals(Arrays.asList("traceparent", "nop-server-seq"),
                DevToolsCorsFilter.EXPOSED_RESPONSE_HEADERS);
        assertFalse(DevToolsCorsFilter.EXPOSED_RESPONSE_HEADERS.contains("nop-id"));
        assertTrue(DevToolsCorsFilter.ALLOWED_REQUEST_HEADERS.contains("nop-id"));
        List<String> copy = DevToolsCorsFilter.EXPOSED_RESPONSE_HEADERS;
        assertEquals(2, copy.size());
    }
}
