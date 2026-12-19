/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.model.NopActuatorLayerRef;
import io.nop.actuator.support.ActuatorPathHelper;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.resource.ResourceHelper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Path validation and the layer-classification branches that do not touch the VFS. The base and in-memory
 * branches are covered by the Phase 5 container test.
 */
public class TestActuatorPathValidation {
    @Test
    public void testPlainVirtualPathsAccepted() {
        assertEquals("/a/b", ActuatorPathHelper.normalizeVirtualPath("/a/b"));
        assertEquals("/a/b", ActuatorPathHelper.normalizeVirtualPath("/a//b"));
        assertEquals("/a/b", ActuatorPathHelper.normalizeVirtualPath("/a/./b"));
        assertEquals("/", ActuatorPathHelper.normalizeVirtualPath("/"));
    }

    @Test
    public void testPlainVirtualPathsRejected() {
        assertInvalidPath(() -> ActuatorPathHelper.normalizeVirtualPath(null));
        assertInvalidPath(() -> ActuatorPathHelper.normalizeVirtualPath("a/b"));
        assertInvalidPath(() -> ActuatorPathHelper.normalizeVirtualPath("/a/../b"));
        assertInvalidPath(() -> ActuatorPathHelper.normalizeVirtualPath("/a\\b"));
        assertInvalidPath(() -> ActuatorPathHelper.normalizeVirtualPath("dump:/a"));
        assertInvalidPath(() -> ActuatorPathHelper.normalizeVirtualPath("classpath:a.txt"));
        assertInvalidPath(() -> ActuatorPathHelper.normalizeVirtualPath("temp:/x"));
    }

    @Test
    public void testInternalPathRejectedWithOwnCode() {
        NopException e = assertThrows(NopException.class,
                () -> ActuatorPathHelper.normalizeVirtualPath("/_dump/nop/core/a.xml"));
        assertEquals("nop.err.actuator.internal-path-not-allowed", e.getErrorCode());
        assertEquals("/_dump/nop/core/a.xml", e.getParam("path"));
    }

    @Test
    public void testDumpPaths() {
        assertEquals("/a/b", ActuatorPathHelper.validateDumpPath("/a/b"));
        assertEquals("/a/b", ActuatorPathHelper.validateDumpPath("a/b"));
        assertEquals("/", ActuatorPathHelper.validateDumpPath("/"));

        assertInvalidPath(() -> ActuatorPathHelper.validateDumpPath("../etc/passwd"));
        assertInvalidPath(() -> ActuatorPathHelper.validateDumpPath("a/../../b"));
        assertInvalidPath(() -> ActuatorPathHelper.validateDumpPath("C:/x"));
        assertInvalidPath(() -> ActuatorPathHelper.validateDumpPath("http://example.com/x"));
        assertInvalidPath(() -> ActuatorPathHelper.validateDumpPath("\\a\\b"));
        assertInvalidPath(() -> ActuatorPathHelper.validateDumpPath("dump:/a"));
    }

    @Test
    public void testClassifyWithoutVfs() {
        assertNull(ActuatorPathHelper.classify(null));

        NopActuatorLayerRef tenant = ActuatorPathHelper.classify("/_tenant/t1/nop/core/a.xml");
        assertEquals("tenant", tenant.getKind());
        assertEquals("t1", tenant.getId());

        NopActuatorLayerRef delta = ActuatorPathHelper.classify(ResourceHelper.buildDeltaPath("app", "/x/a.xml"));
        assertEquals("delta", delta.getKind());
        assertEquals("app", delta.getId());

        NopActuatorLayerRef unknown = ActuatorPathHelper.classify("/_internal/x.xml");
        assertEquals("unknown", unknown.getKind());
        assertNull(unknown.getId());
    }

    private void assertInvalidPath(Runnable action) {
        NopException e = assertThrows(NopException.class, action::run);
        assertEquals("nop.err.actuator.invalid-path", e.getErrorCode());
    }
}
