/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.collect.ActuatorCapabilitiesCollector;
import io.nop.actuator.model.NopActuatorCapabilitiesResult;
import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.actuator.support.OutputBudget;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.auth.IUserContext;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.module.ModuleManager;
import io.nop.core.module.ModuleModel;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.tenant.ResourceTenantManager;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_DEFAULT_PAGE_SIZE;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_CONFIG_VALUE_LENGTH;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_DUMP_BYTES;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_LINEAGE_DEPTH;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_LINEAGE_NODES;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_MODEL_BYTES;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_PAGE_SIZE;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_RESPONSE_BYTES;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_SQL_TEXT_LENGTH;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_VFS_DEPTH;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_VFS_ENTRIES;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_RATE_LIMIT_MAX_KEYS;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_RATE_LIMIT_PERMITS_PER_SECOND;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Capabilities endpoint through the real GraphQL entry: positive fields, empty/unsupported collector
 * states, guard rejections, enabled visibility and the shared byte budget.
 */
@NopTestConfig(enableActionAuth = OptionalBoolean.FALSE,
        testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
@NopTestProperty(name = "nop.actuator.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.capabilities.enabled", value = "true")
public class TestActuatorCapabilitiesEndpoint extends JunitBaseTestCase {
    @Inject
    IGraphQLEngine graphQLEngine;

    private final AtomicInteger userSeq = new AtomicInteger();

    @Test
    public void testPositiveFields() {
        Map<String, Object> data = data(execute(Map.of(), admin()));

        Map<String, Object> meta = map(data.get("meta"));
        assertEquals("capabilities", meta.get("endpoint"));
        assertEquals(List.of(), meta.get("warnings"));
        assertEquals(0, meta.get("redactedCount"));
        assertEquals(false, meta.get("truncated"));

        Map<String, Object> module = map(data.get("module"));
        assertEquals("nop/actuator", module.get("moduleId"));
        assertEquals("nop-actuator", module.get("moduleName"));
        assertEquals("2.0", module.get("version"));
        assertEquals(true, module.get("classpathPresent"));

        List<Map<String, Object>> endpoints = list(data.get("endpoints"));
        assertEquals(17, endpoints.size());
        List<String> ids = new ArrayList<>();
        Set<String> enabled = new TreeSet<>();
        for (Map<String, Object> endpoint : endpoints) {
            String endpointId = (String) endpoint.get("id");
            ids.add(endpointId);
            assertEquals(true, endpoint.get("readOnly"));
            assertEquals(true, endpoint.get("adminOnly"));
            ActuatorEndpointDescriptor descriptor = ActuatorEndpointRegistry.get(endpointId);
            assertEquals(descriptor.getConfigKey(), endpoint.get("configKey"));
            assertEquals(descriptor.getLayer().getValue(), endpoint.get("layer"));
            assertEquals(descriptor.getSensitivity().getValue(), endpoint.get("sensitivity"));
            assertEquals(descriptor.getDescription(), endpoint.get("description"));
            if (Boolean.TRUE.equals(endpoint.get("enabled")))
                enabled.add(endpointId);
        }
        List<String> sorted = new ArrayList<>(ids);
        sorted.sort(String::compareTo);
        assertEquals(sorted, ids, "endpoints must be sorted by id");
        assertEquals(Set.of("capabilities"), enabled);

        Map<String, Object> limits = map(data.get("limits"));
        assertEquals(CFG_ACTUATOR_MAX_RESPONSE_BYTES.get(), limits.get("maxResponseBytes"));
        assertEquals(CFG_ACTUATOR_DEFAULT_PAGE_SIZE.get(), limits.get("defaultPageSize"));
        assertEquals(CFG_ACTUATOR_MAX_PAGE_SIZE.get(), limits.get("maxPageSize"));
        assertEquals(CFG_ACTUATOR_MAX_MODEL_BYTES.get(), limits.get("maxModelBytes"));
        assertEquals(CFG_ACTUATOR_MAX_DUMP_BYTES.get(), limits.get("maxDumpBytes"));
        assertEquals(CFG_ACTUATOR_MAX_VFS_DEPTH.get(), limits.get("maxVfsDepth"));
        assertEquals(CFG_ACTUATOR_MAX_VFS_ENTRIES.get(), limits.get("maxVfsEntries"));
        assertEquals(CFG_ACTUATOR_MAX_LINEAGE_DEPTH.get(), limits.get("maxLineageDepth"));
        assertEquals(CFG_ACTUATOR_MAX_LINEAGE_NODES.get(), limits.get("maxLineageNodes"));
        assertEquals(CFG_ACTUATOR_MAX_CONFIG_VALUE_LENGTH.get(), limits.get("maxConfigValueLength"));
        assertEquals(CFG_ACTUATOR_MAX_SQL_TEXT_LENGTH.get(), limits.get("maxSqlTextLength"));
        assertEquals(CFG_ACTUATOR_RATE_LIMIT_PERMITS_PER_SECOND.get(), limits.get("rateLimitPermitsPerSecond"));
        assertEquals(CFG_ACTUATOR_RATE_LIMIT_MAX_KEYS.get(), limits.get("rateLimitMaxKeys"));

        Map<String, Object> features = map(data.get("features"));
        assertEquals(false, features.get("modelContentEnabled"));
        assertEquals(false, features.get("beansXmlEnabled"));
        assertEquals(false, features.get("deltaOverridesContentEnabled"));

        Map<String, Object> auth = map(data.get("auth"));
        assertEquals(true, auth.get("userContextPresent"));
        assertEquals(true, auth.get("actionAuthCheckerPresent"));
        assertEquals(List.of("admin", "nop-admin"), auth.get("adminRoles"));

        Map<String, Object> vfs = map(data.get("vfs"));
        assertEquals(true, vfs.get("deltaLayerIdsSupported"));
        assertEquals(VirtualFileSystem.instance().getDeltaLayerIds().size(), vfs.get("deltaLayerCount"));
        assertEquals(VirtualFileSystem.instance().getInMemoryLayer() != null, vfs.get("inMemoryLayerPresent"));
        assertEquals(ResourceTenantManager.instance().isEnableTenantResource(), vfs.get("tenantLayerEnabled"));

        assertFalse(AppConfig.isDebugMode(), "nop.debug must not be set for this test");
        assertEquals(false, data.get("debugMode"));
    }

    @Test
    public void testCollectorEmptyAndUnsupportedStates() {
        ActuatorCapabilitiesCollector collector = new ActuatorCapabilitiesCollector();
        NopActuatorResultMeta meta = new NopActuatorResultMeta();

        ModuleModel module = ModuleManager.instance().getEnabledModuleMap(false).get("nop-actuator");
        assertNotNull(module, "nop-actuator module must be discovered");

        NopActuatorCapabilitiesResult unsupported = collector.collect(new OutputBudget(1024 * 1024), meta,
                ModuleManager.instance(), null, VirtualFileSystem.instance(), null, false, false, false, false);
        assertFalse(unsupported.getVfs().isDeltaLayerIdsSupported());
        assertNull(unsupported.getVfs().getDeltaLayerCount());
        assertTrue(unsupported.getEndpoints().stream().noneMatch(e -> e.isEnabled()),
                "without a bean container no endpoint can be enabled");
        assertFalse(unsupported.getAuth().isUserContextPresent());
        assertFalse(unsupported.getAuth().isActionAuthCheckerPresent());

        NopActuatorCapabilitiesResult empty = collector.collect(new OutputBudget(1024 * 1024), meta,
                ModuleManager.instance(), null, VirtualFileSystem.instance(), List.of(), false, false, false, false);
        assertTrue(empty.getVfs().isDeltaLayerIdsSupported());
        assertEquals(0, empty.getVfs().getDeltaLayerCount());
    }

    @Test
    public void testNonAdminRejected() {
        String errorCode = errorCodeOf(Map.of(), new TestUserContext("cap-plain", "user"));
        assertEquals("nop.err.actuator.permission-denied", errorCode);
    }

    @Test
    public void testNoUserRejected() {
        IUserContext.set(null);
        String errorCode = errorCodeOf(Map.of(), null);
        assertEquals("nop.err.actuator.no-auth", errorCode);
    }

    @Test
    public void testEnabledOperationIsCallable() {
        Map<String, ?> operations = graphQLEngine.getSchemaLoader().getBizOperationDefinitions("NopActuator");
        assertNotNull(operations);
        assertTrue(operations.containsKey("capabilities"), "enabled capabilities operation must exist");
        assertEquals(0, execute(Map.of(), admin()).getStatus());
    }

    @Test
    public void testBudgetTruncation() {
        try {
            setTestConfig("nop.actuator.max-response-bytes", 1);
            Map<String, Object> data = data(execute(Map.of(), admin()));
            assertEquals(true, map(data.get("meta")).get("truncated"));
        } finally {
            clearTestConfig("nop.actuator.max-response-bytes");
        }
    }

    private TestUserContext admin() {
        return new TestUserContext("cap-admin-" + userSeq.incrementAndGet(), "admin");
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

    private String errorCodeOf(Map<String, Object> args, IUserContext user) {
        try {
            ApiResponse<?> response = execute(args, user);
            return response.getStatus() == 0 ? null : response.getCode();
        } catch (NopException e) {
            return e.getErrorCode();
        }
    }

    private ApiResponse<?> execute(Map<String, Object> args, IUserContext user) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(args);
        IGraphQLExecutionContext context = graphQLEngine.newRpcContext(GraphQLOperationType.query,
                "NopActuator__capabilities", request);
        if (user != null)
            context.getServiceContext().setUserContext(user);
        return graphQLEngine.executeRpc(context);
    }
}
