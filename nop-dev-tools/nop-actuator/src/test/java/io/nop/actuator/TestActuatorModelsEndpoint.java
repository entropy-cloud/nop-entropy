/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.endpoint.NopActuatorModelsEndpoint;
import io.nop.actuator.support.ActuatorCursor;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.resource.component.ComponentModelConfig;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_PAGE_SIZE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Models endpoint: registry fidelity (total, sorting, per-config fields), cursor round trip and rejection,
 * limit clamping, and inventory traversal bounds, ordering and path validation.
 */
@NopTestConfig(enableActionAuth = OptionalBoolean.FALSE,
        testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
@NopTestProperty(name = "nop.actuator.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.models.enabled", value = "true")
public class TestActuatorModelsEndpoint extends JunitBaseTestCase {
    @Inject
    IGraphQLEngine graphQLEngine;

    private final AtomicInteger userSeq = new AtomicInteger();

    @Test
    public void testRegistryMatchesLiveModelConfigs() {
        Map<String, ComponentModelConfig> configs = ResourceComponentManager.instance().getAllModelConfigs();
        List<Map<String, Object>> modelTypes = new ArrayList<>();
        String cursor = null;
        int total = -1;
        do {
            Map<String, Object> data = data(execute(Map.of("limit", CFG_ACTUATOR_MAX_PAGE_SIZE.get(),
                    "cursor", cursor == null ? "" : cursor)));
            assertEquals("registry", data.get("mode"));
            assertNull(data.get("inventory"), "registry mode must report inventory=null");
            Map<String, Object> registry = map(data.get("registry"));
            total = ((Number) registry.get("total")).intValue();
            modelTypes.addAll(list(registry.get("modelTypes")));
            cursor = (String) map(data.get("meta")).get("nextCursor");
        } while (cursor != null);

        assertEquals(configs.size(), total);
        assertEquals(total, modelTypes.size());

        List<String> seen = new ArrayList<>();
        boolean anyXdef = false;
        boolean anyFileTypes = false;
        for (Map<String, Object> info : modelTypes) {
            String modelType = (String) info.get("modelType");
            seen.add(modelType);
            ComponentModelConfig config = configs.get(modelType);
            assertNotNull(config, "reported model type must exist in the live registry: " + modelType);
            assertEquals(config.getXdefPath(), info.get("xdefPath"));
            assertEquals(config.getResolveInDir(), info.get("resolveInDir"));
            assertEquals(config.getPrimarySaverFileType(), info.get("primarySaverFileType"));
            assertEquals(new ArrayList<>(config.getLoaders().keySet()), info.get("fileTypes"));
            if (info.get("xdefPath") != null)
                anyXdef = true;
            if (!((List<?>) info.get("fileTypes")).isEmpty())
                anyFileTypes = true;
        }
        List<String> sorted = new ArrayList<>(seen);
        sorted.sort(String::compareTo);
        assertEquals(sorted, seen, "model types must be sorted");
        assertTrue(anyXdef, "at least one model type must declare an xdef path");
        assertTrue(anyFileTypes, "at least one model type must declare loader file types");
    }

    @Test
    public void testRegistryPagingAndCursorRejection() {
        Map<String, Object> first = data(execute(Map.of("limit", 2)));
        List<Map<String, Object>> firstPage = list(map(first.get("registry")).get("modelTypes"));
        assertEquals(2, firstPage.size());
        String cursor = (String) map(first.get("meta")).get("nextCursor");
        assertNotNull(cursor, "more than two model types are registered");

        Map<String, Object> second = data(execute(Map.of("limit", 2, "cursor", cursor)));
        List<Map<String, Object>> secondPage = list(map(second.get("registry")).get("modelTypes"));
        List<String> allTypes = new ArrayList<>(ResourceComponentManager.instance().getAllModelConfigs().keySet());
        allTypes.sort(String::compareTo);
        assertEquals(allTypes.get(0), firstPage.get(0).get("modelType"));
        assertEquals(allTypes.get(1), firstPage.get(1).get("modelType"));
        assertEquals(allTypes.get(2), secondPage.get(0).get("modelType"),
                "the second page must continue after the first page's last key");

        String vfsCursor = ActuatorCursor.encode("vfs", ActuatorCursor.scope(Map.of("mode", "registry")), "x");
        assertEquals("nop.err.actuator.invalid-cursor", errorCodeOf(Map.of("cursor", vfsCursor)));

        assertEquals("nop.err.actuator.invalid-cursor",
                errorCodeOf(Map.of("cursor", cursor, "path", "/nop")),
                "a registry cursor must not be accepted by the inventory scope");
    }

    @Test
    public void testLimitClamped() {
        Map<String, Object> data = data(execute(Map.of("limit", CFG_ACTUATOR_MAX_PAGE_SIZE.get() + 100)));
        assertTrue(list(map(data.get("meta")).get("warnings")).contains("limit-clamped"));
    }

    @Test
    public void testInventoryTraversal() {
        Map<String, Object> depthOne = data(execute(Map.of("path", "/nop/actuator", "depth", 1)));
        assertEquals("inventory", depthOne.get("mode"));
        assertNull(depthOne.get("registry"), "inventory mode must report registry=null");
        Map<String, Object> inventory = map(depthOne.get("inventory"));
        assertNull(inventory.get("total"));
        List<Map<String, Object>> entries = list(inventory.get("entries"));
        assertFalse(entries.isEmpty());
        List<String> paths = new ArrayList<>();
        for (Map<String, Object> entry : entries) {
            String path = (String) entry.get("path");
            paths.add(path);
            assertTrue(path.startsWith("/nop/actuator/"), "unexpected path: " + path);
            assertFalse(path.substring("/nop/actuator/".length()).contains("/"), "depth=1 must not expand deeper: " + path);
            assertNotNull(entry.get("resolvedPath"));
            assertNotNull(entry.get("layer"));
            if (path.endsWith("app.module.yaml"))
                assertEquals("module.yaml", entry.get("fileType"));
        }
        assertTrue(paths.contains("/nop/actuator/app.module.yaml"));
        List<String> sorted = new ArrayList<>(paths);
        sorted.sort(String::compareTo);
        assertEquals(sorted, paths, "entries must be sorted by path");

        Map<String, Object> depthTwo = data(execute(Map.of("path", "/nop/actuator", "depth", 2)));
        List<String> deepPaths = new ArrayList<>();
        for (Map<String, Object> entry : list(map(depthTwo.get("inventory")).get("entries"))) {
            deepPaths.add((String) entry.get("path"));
        }
        assertTrue(deepPaths.contains("/nop/actuator/beans/app-actuator.beans.xml"),
                "depth=2 must expand one directory level");

        Map<String, Object> missing = data(execute(Map.of("path", "/no/such/dir")));
        assertTrue(list(map(missing.get("inventory")).get("entries")).isEmpty());
    }

    @Test
    public void testInventoryEntryBound() {
        try {
            setTestConfig("nop.actuator.max-vfs-entries", 3);
            Map<String, Object> data = data(execute(Map.of("path", "/nop")));
            assertEquals(3, list(map(data.get("inventory")).get("entries")).size());
            assertEquals(true, map(data.get("meta")).get("truncated"));
        } finally {
            clearTestConfig("nop.actuator.max-vfs-entries");
        }
    }

    @Test
    public void testPathValidation() {
        assertEquals("nop.err.actuator.internal-path-not-allowed", errorCodeOf(Map.of("path", "/_internal")));
        assertEquals("nop.err.actuator.invalid-path", errorCodeOf(Map.of("path", "/a/../b")));
        assertEquals("nop.err.actuator.invalid-path", errorCodeOf(Map.of("path", "/a\\b")));
        assertEquals("nop.err.actuator.invalid-path", errorCodeOf(Map.of("path", "dump:/x")));
    }

    @Test
    public void testDepthAndDefaultNormalization() {
        assertEquals(1, NopActuatorModelsEndpoint.normalizeDepth(null, 3));
        assertEquals(3, NopActuatorModelsEndpoint.normalizeDepth(10, 3), "depth can only be lowered");
        assertEquals(2, NopActuatorModelsEndpoint.normalizeDepth(2, 3));
        assertEquals(1, NopActuatorModelsEndpoint.normalizeDepth(0, 3));
        assertEquals("registry", NopActuatorModelsEndpoint.normalizeMode(null));
        assertEquals("registry", NopActuatorModelsEndpoint.normalizeMode("  "));
        assertEquals("inventory", NopActuatorModelsEndpoint.normalizeMode(" /nop "));
    }

    private TestUserContext admin() {
        return new TestUserContext("models-admin-" + userSeq.incrementAndGet(), "admin");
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
        Map<String, Object> requestArgs = new LinkedHashMap<>(args);
        requestArgs.values().removeIf(v -> "".equals(v));
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(requestArgs);
        IGraphQLExecutionContext context = graphQLEngine.newRpcContext(GraphQLOperationType.query,
                "NopActuator__models", request);
        context.getServiceContext().setUserContext(admin());
        return graphQLEngine.executeRpc(context);
    }
}
