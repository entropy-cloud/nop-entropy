/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.model.NopActuatorModelDetailResult;
import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.actuator.security.ActuatorRedactor;
import io.nop.actuator.support.OutputBudget;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.component.IResourceComponentManager;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2650 Phase 4: information-exposure regressions (findings nop-actuator F-01/F-02).
 * 1. The model endpoint must refuse file CONTENT for configuration/secret paths
 *    ({@code .yaml}/ {@code .beans.xml}/secret suffix forms) and for paths that
 *    are neither registered model types nor plain text — the {@code /_}
 *    blacklist alone is not a whitelist.
 * 2. {@code redactText} must mask standalone secret value lines, colon-form
 *    keys ({@code accessKey: ...}), {@code .env} assignments and PEM bodies.
 * 3. {@code vfs}/{@code models} must not return physical filesystem/jar paths:
 *    {@code resolvedPath} becomes a {@code <classpath>}/{@code <jar>}
 *    placeholder unless {@code nop.actuator.expose-resolved-path=true}.
 */
@NopTestConfig(enableActionAuth = OptionalBoolean.FALSE,
        testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
@NopTestProperty(name = "nop.actuator.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.model.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.vfs.enabled", value = "true")
public class Test2650ActuatorExposure extends JunitBaseTestCase {
    private static final String CONFIG_YAML = "/nop/actuator/app.module.yaml";
    private static final String BEANS_XML = "/nop/actuator/beans/test-actuator.beans.xml";

    @Inject
    IGraphQLEngine graphQLEngine;

    private final AtomicInteger userSeq = new AtomicInteger();

    // ---- 1. model content: deny-list + registered-model-type whitelist ----

    @Test
    public void testTextContentOfConfigYamlIsRefused() {
        try {
            setTestConfig("nop.actuator.endpoint.model.content-enabled", true);
            Map<String, Object> data = data(execute(Map.of("path", CONFIG_YAML, "view", "text")));
            Map<String, Object> content = map(data.get("content"));
            assertNull(content.get("text"), "config yaml content must not be returned");
            assertEquals("path-not-allowed", content.get("omittedReason"));
        } finally {
            clearTestConfig("nop.actuator.endpoint.model.content-enabled");
        }
    }

    @Test
    public void testTextContentOfBeansXmlIsRefused() {
        try {
            setTestConfig("nop.actuator.endpoint.model.content-enabled", true);
            Map<String, Object> data = data(execute(Map.of("path", BEANS_XML, "view", "text")));
            Map<String, Object> content = map(data.get("content"));
            assertNull(content.get("text"), "beans.xml content must not be returned");
            assertEquals("path-not-allowed", content.get("omittedReason"));
        } finally {
            clearTestConfig("nop.actuator.endpoint.model.content-enabled");
        }
    }

    @Test
    public void testPlainTextDocContentIsStillAllowed() {
        // negative control: the whitelist keeps legitimate plain-text content readable
        try {
            setTestConfig("nop.actuator.endpoint.model.content-enabled", true);
            Map<String, Object> data = data(execute(Map.of(
                    "path", "/nop/actuator/test/long-text.txt", "view", "text")));
            Map<String, Object> content = map(data.get("content"));
            assertNotNull(content.get("text"), "plain .txt docs stay readable");
            assertNull(content.get("omittedReason"));
        } finally {
            clearTestConfig("nop.actuator.endpoint.model.content-enabled");
        }
    }

    // ---- 2. redactText coverage ----

    @Test
    public void testStandaloneSecretValueLineIsMasked() {
        ActuatorRedactor redactor = new ActuatorRedactor();
        String text = "database:\n  username: app\n  password:\n    hunter2-secret-value\n";
        ActuatorRedactor.RedactionResult<String> result = redactor.redactText(text);
        assertFalse(result.getValue().contains("hunter2-secret-value"),
                "standalone value line under a secret key must be masked: " + result.getValue());
        assertTrue(result.getRedactedCount() > 0);
    }

    @Test
    public void testColonFormSecretKeyIsMasked() {
        ActuatorRedactor redactor = new ActuatorRedactor();
        String text = "accessKey: AKIAIOSFOEXAMPLE99\nregion: us-east-1\n";
        String redacted = redactor.redactText(text).getValue();
        assertFalse(redacted.contains("AKIAIOSFOEXAMPLE99"), "colon-form secret must be masked: " + redacted);
        assertTrue(redacted.contains("region: us-east-1"), "non-secret lines stay intact: " + redacted);
    }

    @Test
    public void testEnvFormAssignmentIsMasked() {
        ActuatorRedactor redactor = new ActuatorRedactor();
        String redacted = redactor.redactText("DB_PASSWORD=hunter2\nHOME=/home/app\n").getValue();
        assertFalse(redacted.contains("hunter2"), ".env secret assignment must be masked: " + redacted);
        assertTrue(redacted.contains("HOME=/home/app"));
    }

    @Test
    public void testPemBlockIsMasked() {
        ActuatorRedactor redactor = new ActuatorRedactor();
        String text = "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBg\n-----END PRIVATE KEY-----\n";
        String redacted = redactor.redactText(text).getValue();
        assertFalse(redacted.contains("MIIEvQIBADANBg"), "PEM body must be masked: " + redacted);
    }

    // ---- 3. resolvedPath masking ----

    @Test
    public void testVfsResolvedPathIsPlaceheld() {
        Map<String, Object> data = data(executeVfs(Map.of("path", CONFIG_YAML)));
        assertEquals(true, data.get("exists"));
        String resolved = (String) data.get("resolvedPath");
        assertNotNull(resolved);
        assertTrue(resolved.startsWith("<classpath>") || resolved.startsWith("<jar>"),
                "physical path must be replaced by a placeholder, got: " + resolved);
        assertFalse(resolved.contains("/Volumes"), "no physical directory may leak: " + resolved);
        assertFalse(resolved.contains("file:"), "no file/jar URL may leak: " + resolved);
    }

    @Test
    public void testExposeResolvedPathConfigReturnsPhysicalPath() {
        try {
            setTestConfig("nop.actuator.expose-resolved-path", true);
            Map<String, Object> data = data(executeVfs(Map.of("path", CONFIG_YAML)));
            String resolved = (String) data.get("resolvedPath");
            assertNotNull(resolved);
            assertFalse(resolved.startsWith("<classpath>"),
                    "explicit switch returns the physical path");
        } finally {
            clearTestConfig("nop.actuator.expose-resolved-path");
        }
    }

    @Test
    public void testModelDetailResolvedPathIsPlaceheld() {
        NopActuatorModelDetailResult result = new io.nop.actuator.collect.ActuatorModelCollector()
                .collectDetail(new OutputBudget(1024 * 1024), new NopActuatorResultMeta(),
                        (IResourceComponentManager) Proxy.newProxyInstance(getClass().getClassLoader(),
                                new Class[]{IResourceComponentManager.class}, (p, method, args) -> null),
                        VirtualFileSystem.instance(), "/nop/schema/xmeta.xdef", "meta", false,
                        new ActuatorRedactor(), 1024 * 1024);
        String resolved = result.getResolvedPath();
        assertNotNull(resolved);
        assertTrue(resolved.startsWith("<classpath>") || resolved.startsWith("<jar>"),
                "model detail resolvedPath must be a placeholder, got: " + resolved);
    }

    private ApiResponse<?> execute(Map<String, Object> args) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(new LinkedHashMap<>(args));
        IGraphQLExecutionContext context = graphQLEngine.newRpcContext(GraphQLOperationType.query,
                "NopActuator__model", request);
        context.getServiceContext().setUserContext(new TestUserContext("model-admin-" + userSeq.incrementAndGet(), "admin"));
        return graphQLEngine.executeRpc(context);
    }

    private ApiResponse<?> executeVfs(Map<String, Object> args) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(new LinkedHashMap<>(args));
        IGraphQLExecutionContext context = graphQLEngine.newRpcContext(GraphQLOperationType.query,
                "NopActuator__vfs", request);
        context.getServiceContext().setUserContext(new TestUserContext("model-admin-" + userSeq.incrementAndGet(), "admin"));
        return graphQLEngine.executeRpc(context);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> data(ApiResponse<?> response) {
        assertEquals(0, response.getStatus(), "expected success: " + JsonTool.serialize(response, false));
        return (Map<String, Object>) response.getData();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(Object value) {
        assertNotNull(value);
        return (Map<String, Object>) value;
    }
}
