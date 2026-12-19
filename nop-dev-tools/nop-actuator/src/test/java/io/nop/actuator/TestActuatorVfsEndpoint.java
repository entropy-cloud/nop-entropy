/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.endpoint.NopActuatorVfsEndpoint;
import io.nop.actuator.support.ActuatorCursor;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VFS endpoint: positive listing, file/missing roots, illegal paths, depth, stat, pagination and collection
 * bounds. Metadata only - the endpoint never reads content.
 */
@NopTestConfig(enableActionAuth = OptionalBoolean.FALSE,
        testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
@NopTestProperty(name = "nop.actuator.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.vfs.enabled", value = "true")
public class TestActuatorVfsEndpoint extends JunitBaseTestCase {
    private final AtomicInteger userSeq = new AtomicInteger();

    @Inject
    IGraphQLEngine graphQLEngine;

    @Test
    public void testPositiveDirectory() {
        Map<String, Object> data = data(execute(Map.of("path", "/nop")));
        assertEquals("/nop", data.get("path"));
        assertEquals(true, data.get("exists"));
        assertEquals(true, data.get("directory"));
        assertNotNull(data.get("resolvedPath"));
        assertNotNull(map(data.get("layer")).get("kind"));
        assertNull(data.get("total"));

        List<Map<String, Object>> children = list(data.get("children"));
        assertFalse(children.isEmpty());
        List<String> paths = new ArrayList<>();
        for (Map<String, Object> child : children) {
            paths.add((String) child.get("path"));
            assertEquals(true, child.get("exists"));
            assertNotNull(child.get("resolvedPath"));
            assertNotNull(child.get("layer"));
            assertNull(child.get("size"), "stat=false must not read size");
            assertNull(child.get("lastModified"), "stat=false must not read lastModified");
        }
        List<String> sorted = new ArrayList<>(paths);
        sorted.sort(String::compareTo);
        assertEquals(sorted, paths);
    }

    @Test
    public void testFileAndMissingRoots() {
        Map<String, Object> file = data(execute(Map.of("path", "/nop/actuator/app.module.yaml")));
        assertEquals(true, file.get("exists"));
        assertEquals(false, file.get("directory"));
        assertNotNull(file.get("resolvedPath"));
        assertTrue(list(file.get("children")).isEmpty());

        Map<String, Object> missing = data(execute(Map.of("path", "/no/such/path")));
        assertEquals(false, missing.get("exists"));
        assertTrue(list(missing.get("children")).isEmpty());
    }

    @Test
    public void testPathValidation() {
        assertEquals("nop.err.actuator.internal-path-not-allowed", errorCodeOf(Map.of("path", "/_internal")));
        assertEquals("nop.err.actuator.invalid-path", errorCodeOf(Map.of("path", "/a/../b")));
        assertEquals("nop.err.actuator.invalid-path", errorCodeOf(Map.of("path", "/a\\b")));
        assertEquals("nop.err.actuator.invalid-path", errorCodeOf(Map.of("path", "dump:/x")));
        assertEquals("nop.err.actuator.invalid-path", errorCodeOf(Map.of("path", "classpath:/x")));
    }

    @Test
    public void testDepth() {
        List<String> depthOne = childPaths(data(execute(Map.of("path", "/nop/actuator", "depth", 1))));
        for (String path : depthOne) {
            assertFalse(path.substring("/nop/actuator/".length()).contains("/"), "depth=1 expanded: " + path);
        }

        List<String> depthTwo = childPaths(data(execute(Map.of("path", "/nop/actuator", "depth", 2))));
        assertTrue(depthTwo.contains("/nop/actuator/beans/app-actuator.beans.xml"));
        assertTrue(depthTwo.size() > depthOne.size());
    }

    @Test
    public void testStat() {
        Map<String, Object> stat = data(execute(Map.of("path", "/nop/actuator/test", "stat", true)));
        List<Map<String, Object>> children = list(stat.get("children"));
        boolean sawFile = false;
        for (Map<String, Object> child : children) {
            if (!Boolean.TRUE.equals(child.get("directory"))) {
                sawFile = true;
                assertNotNull(child.get("size"));
                assertNotNull(child.get("lastModified"));
            }
        }
        assertTrue(sawFile);

        Map<String, Object> secret = child(data(execute(Map.of("path", "/nop/actuator/test", "stat", true))),
                "/nop/actuator/test/secret-model.xml");
        assertTrue(((Number) secret.get("size")).longValue() > 0);
        assertTrue(((Number) secret.get("lastModified")).longValue() > 0);

        Map<String, Object> jarBacked = child(data(execute(Map.of("path", "/nop/schema", "stat", true))),
                "/nop/schema/xmeta.xdef");
        assertTrue(jarBacked.containsKey("size"));
        assertTrue(jarBacked.containsKey("lastModified"));
    }

    private Map<String, Object> child(Map<String, Object> data, String path) {
        for (Map<String, Object> child : list(data.get("children"))) {
            if (path.equals(child.get("path")))
                return child;
        }
        throw new AssertionError("child not found: " + path);
    }

    @Test
    public void testPagingAndClamp() {
        List<String> all = new ArrayList<>();
        String cursor = null;
        do {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("path", "/nop");
            args.put("limit", 3);
            if (cursor != null)
                args.put("cursor", cursor);
            Map<String, Object> data = data(execute(args));
            all.addAll(childPaths(data));
            cursor = (String) map(data.get("meta")).get("nextCursor");
        } while (cursor != null);
        assertEquals(new java.util.LinkedHashSet<>(all).size(), all.size());

        Map<String, Object> clamped = data(execute(Map.of("path", "/nop", "limit", 1000)));
        assertTrue(list(map(clamped.get("meta")).get("warnings")).contains("limit-clamped"));

        String foreign = ActuatorCursor.encode("models", "scope", "x");
        assertEquals("nop.err.actuator.invalid-cursor", errorCodeOf(Map.of("path", "/nop", "cursor", foreign)));
    }

    @Test
    public void testDefaultLimitIsDesignValue() {
        assertEquals(100, NopActuatorVfsEndpoint.normalizeLimit(null));
        assertEquals(7, NopActuatorVfsEndpoint.normalizeLimit(7));
        assertEquals(1, NopActuatorVfsEndpoint.normalizeDepth(null, 3));
        assertEquals(3, NopActuatorVfsEndpoint.normalizeDepth(9, 3));
        assertEquals("/", NopActuatorVfsEndpoint.normalizePath(null));
        assertEquals("/", NopActuatorVfsEndpoint.normalizePath("  "));

        List<String> children = childPaths(data(execute(Map.of("path", "/nop"))));
        assertEquals(Math.min(VirtualFileSystem.instance().getChildren("/nop").size(), 100), children.size());
    }

    @Test
    public void testMaxPageSizeClampsToOne() {
        try {
            setTestConfig("nop.actuator.max-page-size", 1);
            Map<String, Object> data = data(execute(Map.of("path", "/nop")));
            assertEquals(1, childPaths(data).size());
            assertTrue(list(map(data.get("meta")).get("warnings")).contains("limit-clamped"),
                    "the default 100 must flow through clampLimit");
        } finally {
            clearTestConfig("nop.actuator.max-page-size");
        }
    }

    @Test
    public void testCollectionBound() {
        try {
            setTestConfig("nop.actuator.max-vfs-entries", 3);
            Map<String, Object> data = data(execute(Map.of("path", "/nop")));
            assertEquals(3, childPaths(data).size());
            assertEquals(true, map(data.get("meta")).get("truncated"));
        } finally {
            clearTestConfig("nop.actuator.max-vfs-entries");
        }
    }

    private List<String> childPaths(Map<String, Object> data) {
        List<String> paths = new ArrayList<>();
        for (Map<String, Object> child : list(data.get("children"))) {
            paths.add((String) child.get("path"));
        }
        return paths;
    }

    private TestUserContext admin() {
        return new TestUserContext("vfs-admin-" + userSeq.incrementAndGet(), "admin");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> data(ApiResponse<?> response) {
        assertEquals(0, response.getStatus(), "expected success: " + response);
        return (Map<String, Object>) response.getData();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(Object value) {
        assertNotNull(value);
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> list(Object value) {
        assertNotNull(value);
        return (List<Map<String, Object>>) value;
    }

    private String errorCodeOf(Map<String, Object> args) {
        try {
            ApiResponse<?> response = execute(args);
            return response.getStatus() == 0 ? null : response.getCode();
        } catch (NopException e) {
            return e.getErrorCode();
        }
    }

    private ApiResponse<?> execute(Map<String, Object> args) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(new LinkedHashMap<>(args));
        IGraphQLExecutionContext context = graphQLEngine.newRpcContext(GraphQLOperationType.query,
                "NopActuator__vfs", request);
        context.getServiceContext().setUserContext(admin());
        return graphQLEngine.executeRpc(context);
    }
}
