/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.collect.ActuatorModelCollector;
import io.nop.actuator.endpoint.NopActuatorModelEndpoint;
import io.nop.actuator.model.NopActuatorModelDetailResult;
import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.actuator.security.ActuatorRedactor;
import io.nop.actuator.support.OutputBudget;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.component.ComponentModelConfig;
import io.nop.core.resource.component.IResourceComponentManager;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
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
 * Model endpoint: meta view fidelity, honest states for unregistered/non-existent resources, redaction,
 * content gating, truncation, view validation and json serialization branches.
 */
@NopTestConfig(enableActionAuth = OptionalBoolean.FALSE,
        testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
@NopTestProperty(name = "nop.actuator.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.model.enabled", value = "true")
public class TestActuatorModelEndpoint extends JunitBaseTestCase {
    private static final String SECRET_MODEL = "/nop/actuator/test/secret-model.xml";
    private static final String BAD_MODEL = "/nop/actuator/test/bad-model.xmeta";
    private static final String LONG_TEXT = "/nop/actuator/test/long-text.txt";
    private static final String XDEF_MODEL = "/nop/schema/xmeta.xdef";
    private static final String XLIB_MODEL = "/nop/core/xlib/file.xlib";

    @Inject
    IGraphQLEngine graphQLEngine;

    private final AtomicInteger userSeq = new AtomicInteger();

    @Test
    public void testMetaView() {
        ComponentModelConfig config = ResourceComponentManager.instance().getModelConfigByModelPath(XDEF_MODEL);
        assertNotNull(config, "fixture model path must be registered: " + XDEF_MODEL);

        Map<String, Object> data = data(execute(Map.of("path", XDEF_MODEL)));
        assertEquals(XDEF_MODEL, data.get("path"));
        assertEquals(true, data.get("exists"));
        assertNull(data.get("content"), "meta view must not return content");
        assertNotNull(data.get("resolvedPath"));
        assertNotNull(map(data.get("layer")).get("kind"));
        assertEquals(config.getModelType(), data.get("modelType"));
        assertEquals(config.getXdefPath(), data.get("xdefPath"));
        assertTrue(data.containsKey("size"));
        assertTrue(data.containsKey("lastModified"));
        assertEquals(ResourceComponentManager.instance().getModelDepends(XDEF_MODEL) != null, data.get("tracked"));

        Map<String, Object> file = data(execute(Map.of("path", SECRET_MODEL)));
        assertEquals(true, file.get("exists"));
        assertTrue(((Number) file.get("size")).longValue() > 0);
        assertTrue(((Number) file.get("lastModified")).longValue() > 0);

        Map<String, Object> plain = data(execute(Map.of("path", "/nop/actuator/app.module.yaml")));
        assertEquals(true, plain.get("exists"));
        assertNull(plain.get("modelType"), "app.module.yaml is not a registered model type");
        assertEquals("module.yaml", plain.get("fileType"));
        assertTrue(((Number) plain.get("size")).longValue() > 0);
        assertTrue(((Number) plain.get("lastModified")).longValue() > 0);
    }

    @Test
    public void testXmlViewRedaction() {
        try {
            setTestConfig("nop.actuator.endpoint.model.content-enabled", true);
            Map<String, Object> data = data(execute(Map.of("path", SECRET_MODEL, "view", "xml")));
            Map<String, Object> content = map(data.get("content"));
            assertNotNull(content.get("text"));
            assertEquals("structured", content.get("redactionMode"));
            int redacted = ((Number) content.get("redactedCount")).intValue();
            assertTrue(redacted > 0, "secret properties must be masked");
            assertEquals(redacted, ((Number) map(data.get("meta")).get("redactedCount")).intValue());

            String serialized = JsonTool.serialize(data, true);
            assertFalse(serialized.contains("SENTINEL-PASSWORD-VALUE"));
            assertFalse(serialized.contains("SENTINEL-URL-PASSWORD"));
            assertFalse(serialized.contains("SENTINEL-CTOR-LITERAL"));
        } finally {
            clearTestConfig("nop.actuator.endpoint.model.content-enabled");
        }
    }

    @Test
    public void testTextView() {
        try {
            setTestConfig("nop.actuator.endpoint.model.content-enabled", true);
            Map<String, Object> data = data(execute(Map.of("path", LONG_TEXT, "view", "text")));
            Map<String, Object> content = map(data.get("content"));
            assertNotNull(content.get("text"));
            assertEquals("best-effort-text", content.get("redactionMode"));
        } finally {
            clearTestConfig("nop.actuator.endpoint.model.content-enabled");
        }
    }

    @Test
    public void testContentDisabledIsNotAnError() {
        Map<String, Object> data = data(execute(Map.of("path", SECRET_MODEL, "view", "xml")));
        assertEquals("content-disabled", map(data.get("content")).get("omittedReason"));
    }

    @Test
    public void testMissingPath() {
        Map<String, Object> data = data(execute(Map.of("path", "/no/such/file.xml")));
        assertEquals(false, data.get("exists"));
        assertNull(data.get("content"));
        assertNull(data.get("resolvedPath"));

        for (String view : List.of("xml", "text", "json")) {
            Map<String, Object> viewData = data(execute(Map.of("path", "/no/such/file.xml", "view", view)));
            assertEquals(false, viewData.get("exists"));
            assertNull(viewData.get("content"),
                    "a non-existent resource must return content=null for view=" + view);
        }
    }

    @Test
    public void testPathValidation() {
        assertEquals("nop.err.actuator.internal-path-not-allowed",
                errorCodeOf(Map.of("path", "/_internal")));
        assertEquals("nop.err.actuator.invalid-path", errorCodeOf(Map.of("path", "/a/../b")));
    }

    @Test
    public void testInvalidArguments() {
        assertEquals("nop.err.actuator.invalid-argument",
                errorCodeOf(Map.of("path", SECRET_MODEL, "maxBytes", 0)));
        assertEquals("nop.err.actuator.invalid-argument",
                errorCodeOf(Map.of("path", SECRET_MODEL, "maxBytes", -1)));
        assertEquals("nop.err.actuator.invalid-argument",
                errorCodeOf(Map.of("path", SECRET_MODEL, "view", "bogus")));
    }

    @Test
    public void testSmallMaxBytesTruncates() {
        try {
            setTestConfig("nop.actuator.endpoint.model.content-enabled", true);
            Map<String, Object> data = data(execute(Map.of("path", LONG_TEXT, "view", "text", "maxBytes", 20)));
            assertEquals(true, map(data.get("content")).get("truncated"));
            assertEquals(true, map(data.get("meta")).get("truncated"));
        } finally {
            clearTestConfig("nop.actuator.endpoint.model.content-enabled");
        }
    }

    @Test
    public void testJsonViewSerializesModel() {
        try {
            setTestConfig("nop.actuator.endpoint.model.content-enabled", true);
            Map<String, Object> data = data(execute(Map.of("path", XLIB_MODEL, "view", "json")));
            assertNull(data.get("loadError"));
            Map<String, Object> content = map(data.get("content"));
            assertNull(content.get("omittedReason"));
            assertNotNull(content.get("text"));
            assertFalse(((String) content.get("text")).isEmpty());
        } finally {
            clearTestConfig("nop.actuator.endpoint.model.content-enabled");
        }
    }

    @Test
    public void testJsonViewNotSerializable() {
        IResourceComponentManager proxy = (IResourceComponentManager) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class[]{IResourceComponentManager.class}, (p, method, args) -> {
                    switch (method.getName()) {
                        case "loadComponentModel":
                            return new Object();
                        case "getModelConfigByModelPath":
                            return null;
                        case "getModelDepends":
                            return null;
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });

        NopActuatorModelDetailResult result = new ActuatorModelCollector().collectDetail(
                new OutputBudget(1024 * 1024), new NopActuatorResultMeta(), proxy,
                VirtualFileSystem.instance(), "/nop/actuator/app.module.yaml", "json", true,
                new ActuatorRedactor(), 1024 * 1024);
        assertEquals("not-json-serializable", result.getContent().getOmittedReason());
    }

    @Test
    public void testJsonViewTruncated() {
        try {
            setTestConfig("nop.actuator.endpoint.model.content-enabled", true);
            Map<String, Object> data = data(execute(Map.of("path", XLIB_MODEL, "view", "json", "maxBytes", 50)));
            assertEquals(true, map(data.get("content")).get("truncated"),
                    "the bounded JSON writer must stop at the byte cap");
            assertEquals(true, map(data.get("meta")).get("truncated"));
        } finally {
            clearTestConfig("nop.actuator.endpoint.model.content-enabled");
        }
    }

    @Test
    public void testJsonViewLoadError() {
        try {
            setTestConfig("nop.actuator.endpoint.model.content-enabled", true);
            Map<String, Object> data = data(execute(Map.of("path", BAD_MODEL, "view", "json")));
            Map<String, Object> error = map(data.get("loadError"));
            assertNotNull(error.get("code"));
            assertNotNull(error.get("message"));
            assertNull(data.get("content"), "a failed load must not return content");
        } finally {
            clearTestConfig("nop.actuator.endpoint.model.content-enabled");
        }
    }

    @Test
    public void testNormalization() {
        assertEquals("meta", NopActuatorModelEndpoint.normalizeView(null));
        assertEquals("meta", NopActuatorModelEndpoint.normalizeView("  "));
        assertEquals("xml", NopActuatorModelEndpoint.normalizeView(" xml "));
        assertEquals("/nop", NopActuatorModelEndpoint.normalizePath(" /nop "));
    }

    private TestUserContext admin() {
        return new TestUserContext("model-admin-" + userSeq.incrementAndGet(), "admin");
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
                "NopActuator__model", request);
        context.getServiceContext().setUserContext(admin());
        return graphQLEngine.executeRpc(context);
    }
}
