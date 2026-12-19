/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.collect.ActuatorConfigCollector;
import io.nop.actuator.model.NopActuatorConfigListResult;
import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.actuator.security.ActuatorRedactor;
import io.nop.actuator.support.OutputBudget;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.config.DefaultConfigReference;
import io.nop.api.core.config.IConfigProvider;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.SourceLocation;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.lang.json.JsonTool;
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
 * Config endpoint: prefix/exact filters, mutual exclusion, value omission, masking reasons and counts,
 * static values, empty prefix semantics, paging, truncation and URL userinfo redaction of locations.
 */
@NopTestConfig(enableActionAuth = OptionalBoolean.FALSE,
        testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
@NopTestProperty(name = "nop.actuator.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.config.enabled", value = "true")
@NopTestProperty(name = "nop.test.actuator.password", value = "SENTINEL-CFG-PASSWORD")
@NopTestProperty(name = "nop.test.actuator.long", value = "0123456789012345678901234567890123456789")
public class TestActuatorConfigEndpoint extends JunitBaseTestCase {
    private static final String PASSWORD = "SENTINEL-CFG-PASSWORD";

    @Inject
    IGraphQLEngine graphQLEngine;

    private final AtomicInteger userSeq = new AtomicInteger();

    @Test
    public void testPrefixFilter() {
        Map<String, Object> data = data(execute(Map.of("prefix", "nop.actuator")));
        List<Map<String, Object>> entries = list(data.get("entries"));
        assertFalse(entries.isEmpty());
        List<String> names = new java.util.ArrayList<>();
        for (Map<String, Object> entry : entries) {
            String name = (String) entry.get("name");
            names.add(name);
            assertTrue(name.startsWith("nop.actuator"));
        }
        List<String> sorted = new java.util.ArrayList<>(names);
        sorted.sort(String::compareTo);
        assertEquals(sorted, names);
        assertEquals(names.size(), ((Number) data.get("total")).intValue());
    }

    @Test
    public void testExactName() {
        Map<String, Object> data = data(execute(Map.of("name", "nop.actuator.max-page-size")));
        List<Map<String, Object>> entries = list(data.get("entries"));
        assertEquals(1, entries.size());
        assertEquals("nop.actuator.max-page-size", entries.get(0).get("name"));
    }

    @Test
    public void testNameAndPrefixMutuallyExclusive() {
        assertEquals("nop.err.actuator.invalid-argument",
                errorCodeOf(Map.of("name", "nop.actuator.max-page-size", "prefix", "nop.actuator")));
    }

    @Test
    public void testIncludeValuesFalse() {
        Map<String, Object> data = data(execute(Map.of("prefix", "nop.actuator", "includeValues", false)));
        for (Map<String, Object> entry : list(data.get("entries"))) {
            assertNull(entry.get("value"));
            assertEquals(true, entry.get("valueOmitted"));
            assertEquals(false, entry.get("masked"));
        }
    }

    @Test
    public void testPasswordMasked() {
        Map<String, Object> data = data(execute(Map.of("name", "nop.test.actuator.password")));
        List<Map<String, Object>> entries = list(data.get("entries"));
        assertEquals(1, entries.size());
        Map<String, Object> entry = entries.get(0);
        assertEquals(true, entry.get("masked"));
        assertEquals("secret-name", entry.get("maskReason"));
        assertNull(entry.get("value"));
        assertNull(entry.get("defaultValue"));

        assertFalse(JsonTool.serialize(data, true).contains(PASSWORD));
        assertEquals(1, ((Number) map(data.get("meta")).get("redactedCount")).intValue(),
                "one masked value counts once");
    }

    @Test
    public void testStaticValues() {
        int staticCount = AppConfig.getConfigProvider().getStaticConfigValues().size();
        int reported = 0;
        String cursor = null;
        do {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("includeStatic", true);
            args.put("limit", 200);
            if (cursor != null)
                args.put("cursor", cursor);
            Map<String, Object> data = data(execute(args));
            for (Map<String, Object> entry : list(data.get("entries"))) {
                if (Boolean.TRUE.equals(entry.get("staticValue")))
                    reported++;
            }
            cursor = (String) map(data.get("meta")).get("nextCursor");
        } while (cursor != null);
        assertEquals(staticCount, reported, "every static config value must be reported when requested");
    }

    @Test
    public void testNoMatchingPrefix() {
        Map<String, Object> data = data(execute(Map.of("prefix", "nop.no.such.prefix")));
        assertTrue(list(data.get("entries")).isEmpty());
        assertEquals(0, ((Number) data.get("total")).intValue());
    }

    @Test
    public void testEmptyPrefixMeansNoFilter() {
        Map<String, Object> data = data(execute(Map.of("prefix", "", "limit", 200)));
        assertEquals(AppConfig.getConfigProvider().getConfigReferences().size(),
                ((Number) data.get("total")).intValue());
        assertFalse(list(data.get("entries")).isEmpty());
    }

    @Test
    public void testPaging() {
        Map<String, Object> first = data(execute(Map.of("limit", 2)));
        List<Map<String, Object>> firstPage = list(first.get("entries"));
        assertEquals(2, firstPage.size());
        String cursor = (String) map(first.get("meta")).get("nextCursor");
        assertNotNull(cursor);

        Map<String, Object> second = data(execute(Map.of("limit", 2, "cursor", cursor)));
        List<Map<String, Object>> secondPage = list(second.get("entries"));
        assertEquals(2, secondPage.size());
        assertTrue(((String) secondPage.get(0).get("name"))
                .compareTo((String) firstPage.get(1).get("name")) > 0);
    }

    @Test
    public void testValueTruncated() {
        try {
            setTestConfig("nop.actuator.max-config-value-length", 5);
            Map<String, Object> data = data(execute(Map.of("name", "nop.test.actuator.long")));
            Map<String, Object> entry = list(data.get("entries")).get(0);
            assertEquals(true, entry.get("valueTruncated"));
            assertEquals(5, ((String) entry.get("value")).length());
        } finally {
            clearTestConfig("nop.actuator.max-config-value-length");
        }
    }

    @Test
    public void testResultShape() {
        Map<String, Object> data = data(execute(Map.of("limit", 1)));
        assertEquals(java.util.Set.of("meta", "total", "entries"), data.keySet(),
                "the result must not carry a raw environment map or other hidden surface");
    }

    @Test
    public void testLocationUserinfoRedacted() {
        DefaultConfigReference<String> reference = new DefaultConfigReference<>(
                SourceLocation.fromPath("http://user:pass@example.com/app.yaml"),
                "test.config.url", String.class, "plain-value");
        IConfigProvider provider = (IConfigProvider) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class[]{IConfigProvider.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getConfigReferences":
                            return Map.of("test.config.url", reference);
                        case "getStaticConfigValues":
                            return Map.of();
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });

        NopActuatorConfigListResult result = new ActuatorConfigCollector().collect(new OutputBudget(1024 * 1024),
                new NopActuatorResultMeta(), provider, null, null, true, false, 10, null, 4096,
                new ActuatorRedactor());
        assertEquals(1, result.getEntries().size());
        String location = result.getEntries().get(0).getLocation();
        assertNotNull(location);
        assertTrue(location.contains("example.com"), location);
        assertFalse(location.contains("user:pass"), location);
    }

    private TestUserContext admin() {
        return new TestUserContext("config-admin-" + userSeq.incrementAndGet(), "admin");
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
                "NopActuator__config", request);
        context.getServiceContext().setUserContext(admin());
        return graphQLEngine.executeRpc(context);
    }
}
