/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.stat.GlobalStatManager;
import io.nop.core.stat.JdbcSqlStatValue;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Read-only posture (design §5.5): no mutation operation, no VFS or statistics change after representative
 * calls of every endpoint, and no write API in the main sources.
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
public class TestActuatorReadOnlySurface extends JunitBaseTestCase {
    private static final String SAMPLE_PATH = "/nop/actuator/app.module.yaml";

    @Inject
    IGraphQLEngine graphQLEngine;

    private final AtomicInteger userSeq = new AtomicInteger();

    @Test
    public void testNoMutationOperation() {
        assertTrueNoMutation();
    }

    @Test
    public void testVfsAndStatsUnchanged() {
        IResource sample = VirtualFileSystem.instance().getResource(SAMPLE_PATH, true);
        boolean existsBefore = sample != null && sample.exists();
        long lastModifiedBefore = existsBefore ? sample.lastModified() : -1;
        String textBefore = existsBefore ? sample.readText() : null;
        boolean inMemoryBefore = VirtualFileSystem.instance().getInMemoryLayer() != null;
        long jdbcBefore = jdbcExecuteCount();
        java.util.Set<String> rpcServerBefore = rpcServerNames();
        int rpcClientBefore = GlobalStatManager.instance().getAllRpcClientStats(false).size();

        callAll();

        IResource after = VirtualFileSystem.instance().getResource(SAMPLE_PATH, true);
        assertEquals(existsBefore, after != null && after.exists());
        assertEquals(lastModifiedBefore, existsBefore ? after.lastModified() : -1);
        assertEquals(textBefore, existsBefore ? after.readText() : null);
        assertEquals(inMemoryBefore, VirtualFileSystem.instance().getInMemoryLayer() != null);
        assertEquals(jdbcBefore, jdbcExecuteCount(), jdbcStatsText());
        assertEquals(rpcClientBefore, GlobalStatManager.instance().getAllRpcClientStats(false).size());

        // The eight calls are themselves RPC operations, so their server stat entries are the only
        // legitimate addition; no pre-existing entry may disappear and nothing else may appear.
        java.util.Set<String> rpcServerAfter = rpcServerNames();
        assertTrue(rpcServerAfter.containsAll(rpcServerBefore), "no existing RPC stat entry may disappear");
        java.util.Set<String> added = new java.util.TreeSet<>(rpcServerAfter);
        added.removeAll(rpcServerBefore);
        assertEquals(8, added.size());
        for (String name : added) {
            assertTrue(name.startsWith("NopActuator"), "only the actuator calls may add stat entries: " + name);
        }
    }

    @Test
    public void testNoWriteApiInMainSources() throws Exception {
        List<String> writeApis = List.of("saveResource(", "getOutputStream(", "writeText(", "refresh(",
                "clearAllCache");
        int occurrences = 0;
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                for (String api : writeApis) {
                    int pos = text.indexOf(api);
                    while (pos >= 0) {
                        occurrences++;
                        pos = text.indexOf(api, pos + api.length());
                    }
                }
            }
        }
        assertEquals(0, occurrences, "the actuator main sources must not call any write API");
    }

    private long jdbcExecuteCount() {
        long count = 0;
        List<JdbcSqlStatValue> stats = GlobalStatManager.instance().getAllJdbcSqlStat(false);
        for (JdbcSqlStatValue stat : stats) {
            count += stat.getExecuteCount();
        }
        return count;
    }

    private String jdbcStatsText() {
        StringBuilder sb = new StringBuilder("jdbc stats: ");
        for (JdbcSqlStatValue stat : GlobalStatManager.instance().getAllJdbcSqlStat(false)) {
            sb.append('[').append(stat.getSql()).append(" x").append(stat.getExecuteCount()).append(']');
        }
        return sb.toString();
    }

    private java.util.Set<String> rpcServerNames() {
        java.util.Set<String> names = new java.util.TreeSet<>();
        GlobalStatManager.instance().getAllRpcServerStats(false)
                .forEach(stat -> names.add(stat.getOperationName()));
        return names;
    }

    private void assertTrueNoMutation() {
        boolean anyMutation = graphQLEngine.getSchemaLoader()
                .getOperationDefinitions(GraphQLOperationType.mutation).stream()
                .anyMatch(def -> def.getName().startsWith("NopActuator"));
        assertFalse(anyMutation, "actuator must expose no mutation operation");
        for (io.nop.actuator.endpoint.IActuatorEndpoint endpoint : io.nop.api.core.ioc.BeanContainer.instance()
                .getBeansOfType(io.nop.actuator.endpoint.IActuatorEndpoint.class).values()) {
            for (java.lang.reflect.Method method : endpoint.getClass().getDeclaredMethods()) {
                assertFalse(method.isAnnotationPresent(
                                io.nop.api.core.annotations.biz.BizMutation.class),
                        "no @BizMutation is allowed: " + method.getName());
            }
        }
    }

    private void callAll() {
        execute("capabilities", Map.of());
        execute("models", Map.of());
        execute("model", Map.of("path", SAMPLE_PATH));
        execute("beans", Map.of());
        execute("config", Map.of("prefix", "nop.actuator"));
        execute("graphqlSchema", Map.of());
        execute("graphqlOperations", Map.of("limit", 1));
        execute("vfs", Map.of("path", "/nop/actuator"));
    }

    private ApiResponse<?> execute(String endpointId, Map<String, Object> args) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(new LinkedHashMap<>(args));
        IGraphQLExecutionContext context = graphQLEngine.newRpcContext(GraphQLOperationType.query,
                "NopActuator__" + endpointId, request);
        context.getServiceContext().setUserContext(
                new TestUserContext("readonly-" + userSeq.incrementAndGet(), "admin"));
        ApiResponse<?> response = graphQLEngine.executeRpc(context);
        assertEquals(0, response.getStatus(), "expected success: " + endpointId + " -> " + response);
        Map<String, Object> data = (Map<String, Object>) response.getData();
        assertNotNull(data.get("meta"), endpointId + " must return meta");
        return response;
    }
}
