/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package com.example.stream.reg5;

/**
 * Test fixture (DESER-FILTER-C, plan 2026-12-02 Phase 4): a serializable
 * interface OUTSIDE every allow-list prefix, used as the proxy-interface of a
 * dynamic-proxy deserialization probe. Lives outside {@code io.nop.*} so the
 * proxy-interface gate is actually exercised (a test-local interface would be
 * admitted by the {@code io.nop.} baseline prefix).
 */
public interface ForeignProxyIface extends java.io.Serializable {
}
