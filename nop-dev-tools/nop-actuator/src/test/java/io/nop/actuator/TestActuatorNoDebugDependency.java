/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.config.AppConfig;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Debug independence (design §4.6): every endpoint works with {@code nop.debug} unset, debugMode is only an
 * information field, and neither the beans file nor the main sources gate on debug.
 */
@NopTestConfig(enableActionAuth = OptionalBoolean.FALSE,
        testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
@NopTestProperty(name = "nop.actuator.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.capabilities.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.models.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.model.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.beans.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.config.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.graphql-schema.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.graphql-operations.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.vfs.enabled", value = "true")
public class TestActuatorNoDebugDependency extends JunitBaseTestCase {
    @Inject
    IGraphQLEngine graphQLEngine;

    private final AtomicInteger userSeq = new AtomicInteger();

    @Test
    public void testAllEndpointsCallableWithoutDebug() {
        assertFalse(AppConfig.isDebugMode(), "nop.debug must not be set for this test");

        execute("capabilities", Map.of());
        execute("models", Map.of());
        execute("model", Map.of("path", "/nop/actuator/app.module.yaml"));
        execute("beans", Map.of());
        execute("config", Map.of("prefix", "nop.actuator"));
        execute("graphqlSchema", Map.of());
        execute("graphqlOperations", Map.of("limit", 1));
        execute("vfs", Map.of("path", "/nop/actuator"));
    }

    @Test
    public void testDebugModeIsInformationOnly() {
        Map<String, Object> data = (Map<String, Object>) execute("capabilities", Map.of()).getData();
        assertEquals(false, data.get("debugMode"));
        assertFalse(AppConfig.isDebugMode());
    }

    @Test
    public void testBeansFileHasNoDebugCondition() throws Exception {
        String beans = Files.readString(Path.of("src/main/resources/_vfs/nop/actuator/beans/app-actuator.beans.xml"),
                StandardCharsets.UTF_8);
        assertFalse(beans.contains("nop.debug"), "beans file must not mention nop.debug");
        assertFalse(beans.contains("enableIfDebug"), "beans file must not use enableIfDebug");
    }

    @Test
    public void testDebugReadOnlyInCapabilitiesInfoPath() throws Exception {
        List<String> files = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(Path.of("src/main/java"))) {
            for (Path file : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (Files.readString(file, StandardCharsets.UTF_8).contains("isDebugMode"))
                    files.add(file.getFileName().toString());
            }
        }
        files.sort(String::compareTo);
        assertEquals(List.of("NopActuatorCapabilitiesEndpoint.java", "NopActuatorCapabilitiesResult.java"),
                files, "isDebugMode may only appear in the capabilities information field path");
    }

    @SuppressWarnings("unchecked")
    private ApiResponse<?> execute(String endpointId, Map<String, Object> args) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(new LinkedHashMap<>(args));
        IGraphQLExecutionContext context = graphQLEngine.newRpcContext(GraphQLOperationType.query,
                "NopActuator__" + endpointId, request);
        context.getServiceContext().setUserContext(
                new TestUserContext("nodebug-" + userSeq.incrementAndGet(), "admin"));
        ApiResponse<?> response = graphQLEngine.executeRpc(context);
        assertEquals(0, response.getStatus(), "expected success: " + endpointId + " -> " + response);
        assertNotNull(((Map<String, Object>) response.getData()).get("meta"));
        return response;
    }
}
