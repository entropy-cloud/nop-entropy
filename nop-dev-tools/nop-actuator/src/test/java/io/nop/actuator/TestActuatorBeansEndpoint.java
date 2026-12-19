/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.collect.ActuatorBeanCollector;
import io.nop.actuator.endpoint.NopActuatorBeansEndpoint;
import io.nop.actuator.model.NopActuatorBeanListResult;
import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.actuator.support.ActuatorCursor;
import io.nop.actuator.support.OutputBudget;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.api.core.ioc.IBeanContainer;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.lang.xml.XNode;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.IGraphQLEngine;
import io.nop.ioc.api.IBeanContainerImplementor;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_PAGE_SIZE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Beans endpoint: summary pagination and fidelity against the container, xml view gating/redaction, view
 * exclusivity, cursor binding and the non-implementor honest branch.
 */
@NopTestConfig(enableActionAuth = OptionalBoolean.FALSE,
        testBeansFile = "/nop/actuator/beans/test-actuator.beans.xml")
@NopTestProperty(name = "nop.core.module.disabled-module-names", value = "nop-auth")
@NopTestProperty(name = "nop.actuator.enabled", value = "true")
@NopTestProperty(name = "nop.actuator.endpoint.beans.enabled", value = "true")
public class TestActuatorBeansEndpoint extends JunitBaseTestCase {
    private static final String SENTINEL = "SENTINEL-BEAN-TOKEN";

    @Inject
    IGraphQLEngine graphQLEngine;

    private final AtomicInteger userSeq = new AtomicInteger();

    @Test
    public void testSummaryMatchesContainer() {
        Map<String, Object> data = data(execute(Map.of("limit", CFG_ACTUATOR_MAX_PAGE_SIZE.get())));
        assertEquals("summary", data.get("view"));
        assertNull(data.get("xml"), "summary view must report xml=null");

        List<Map<String, Object>> beans = list(data.get("beans"));
        IBeanContainerImplementor container = (IBeanContainerImplementor) BeanContainer.instance();
        TreeSet<String> ids = new TreeSet<>();
        for (XNode bean : container.toConfigNode().childrenByTag("bean")) {
            ids.add(bean.attrText("id"));
        }
        assertEquals(((Number) data.get("total")).intValue(), beans.size(),
                "the full page must contain exactly the reported total");

        List<String> seen = new ArrayList<>();
        for (Map<String, Object> bean : beans) {
            String id = (String) bean.get("id");
            seen.add(id);
            assertTrue(ids.contains(id));
            if (Boolean.TRUE.equals(bean.get("resolved"))) {
                assertNotNull(bean.get("scope"));
                assertFalse(((List<?>) bean.get("beanTypes")).isEmpty());
            }
        }
        List<String> sorted = new ArrayList<>(seen);
        sorted.sort(String::compareTo);
        assertEquals(sorted, seen);
        assertTrue(seen.contains("nopActuatorRuntime"));
        assertTrue(seen.contains("nopActuatorBeansEndpoint"));
    }

    @Test
    public void testSummaryPaging() {
        // The container instantiates lazy beans during requests, so materialize the full set first and then
        // compare the pages against it; otherwise the expected set drifts between calls.
        Map<String, Object> full = data(execute(Map.of("limit", CFG_ACTUATOR_MAX_PAGE_SIZE.get())));
        List<String> fullIds = new ArrayList<>();
        for (Map<String, Object> bean : list(full.get("beans"))) {
            fullIds.add((String) bean.get("id"));
        }

        List<String> all = new ArrayList<>();
        String cursor = null;
        do {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("limit", 1);
            if (cursor != null)
                args.put("cursor", cursor);
            Map<String, Object> page = data(execute(args));
            List<Map<String, Object>> beans = list(page.get("beans"));
            assertEquals(1, beans.size());
            all.add((String) beans.get(0).get("id"));
            cursor = (String) map(page.get("meta")).get("nextCursor");
        } while (cursor != null);

        assertEquals(fullIds, all, "paging must enumerate every enabled bean exactly once");
    }

    @Test
    public void testEmptyPageWithConstructedCursor() {
        IBeanContainerImplementor container = (IBeanContainerImplementor) BeanContainer.instance();
        List<String> ids = new ArrayList<>();
        for (XNode bean : container.toConfigNode().childrenByTag("bean")) {
            ids.add(bean.attrText("id"));
        }
        ids.sort(String::compareTo);
        String last = ids.get(ids.size() - 1);
        String cursor = ActuatorCursor.encode("beans",
                ActuatorBeanCollector.scope(ActuatorBeanCollector.VIEW_SUMMARY), last);

        Map<String, Object> data = data(execute(Map.of("cursor", cursor)));
        assertTrue(list(data.get("beans")).isEmpty());
        assertNull(map(data.get("meta")).get("nextCursor"));
    }

    @Test
    public void testCrossEndpointCursorRejected() {
        String cursor = ActuatorCursor.encode("config",
                ActuatorBeanCollector.scope(ActuatorBeanCollector.VIEW_SUMMARY), "x");
        assertEquals("nop.err.actuator.invalid-cursor", errorCodeOf(Map.of("cursor", cursor)));
    }

    @Test
    public void testXmlView() {
        assertEquals("nop.err.actuator.feature-disabled", errorCodeOf(Map.of("view", "xml")));

        try {
            setTestConfig("nop.actuator.endpoint.beans.xml-enabled", true);
            Map<String, Object> data = data(execute(Map.of("view", "xml")));
            assertEquals("xml", data.get("view"));
            assertNull(data.get("beans"), "xml view must report beans=null");

            Map<String, Object> content = map(data.get("xml"));
            assertEquals("structured", content.get("redactionMode"));
            String text = (String) content.get("text");
            assertNotNull(text);
            assertFalse(text.contains(SENTINEL), "secret bean property must be masked");
            assertTrue(text.contains("@cfg:nop.test.placeholder"), "config placeholders must not be expanded");
            assertEquals(content.get("redactedCount"), map(data.get("meta")).get("redactedCount"));

            XNode xml = XNode.parse(text);
            XNode secret = beanById(xml, "testSecretUser");
            assertNotNull(secret);
            XNode tokenProp = secret.childWithAttr("name", "accessToken");
            assertNotNull(tokenProp);
            assertEquals("***", tokenProp.attrText("value"));

            XNode budget = beanById(xml, "testBudgetBean");
            assertNotNull(budget);
            XNode arg = budget.childByTag("constructor-arg");
            assertNotNull(arg);
            assertEquals("0", arg.attrText("index"));
            assertEquals("***", arg.attrText("value"), "constructor-arg literal must be masked");
        } finally {
            clearTestConfig("nop.actuator.endpoint.beans.xml-enabled");
        }
    }

    @Test
    public void testSummaryDoesNotReturnPropertyValues() {
        Map<String, Object> data = data(execute(Map.of("limit", CFG_ACTUATOR_MAX_PAGE_SIZE.get())));
        assertFalse(JsonTool.serialize(data, true).contains(SENTINEL));
    }

    @Test
    public void testXmlViewTruncation() {
        try {
            setTestConfig("nop.actuator.endpoint.beans.xml-enabled", true);
            Map<String, Object> data = data(execute(Map.of("view", "xml", "maxBytes", 20)));
            assertEquals(true, map(data.get("xml")).get("truncated"),
                    "a tiny byte budget must truncate the xml view");
            assertEquals(true, map(data.get("meta")).get("truncated"));
        } finally {
            clearTestConfig("nop.actuator.endpoint.beans.xml-enabled");
        }
    }

    @Test
    public void testInvalidArguments() {
        assertEquals("nop.err.actuator.invalid-argument",
                errorCodeOf(Map.of("view", "xml", "maxBytes", 0)));
        assertEquals("nop.err.actuator.invalid-argument", errorCodeOf(Map.of("view", "bogus")));

        Map<String, Object> clamped = data(execute(Map.of("limit", CFG_ACTUATOR_MAX_PAGE_SIZE.get() + 50)));
        assertTrue(list(map(clamped.get("meta")).get("warnings")).contains("limit-clamped"));
    }

    @Test
    public void testNonImplementorContainer() {
        IBeanContainer container = (IBeanContainer) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class[]{IBeanContainer.class}, (proxy, method, args) -> {
                    throw new UnsupportedOperationException(method.getName());
                });

        NopException e = org.junit.jupiter.api.Assertions.assertThrows(NopException.class,
                () -> new ActuatorBeanCollector().collectSummary(new OutputBudget(1024),
                        new NopActuatorResultMeta(), container, 10, null));
        assertEquals("nop.err.actuator.not-supported", e.getErrorCode());
    }

    @Test
    public void testNormalization() {
        assertEquals("summary", NopActuatorBeansEndpoint.normalizeView(null));
        assertEquals("summary", NopActuatorBeansEndpoint.normalizeView("  "));
        assertEquals("xml", NopActuatorBeansEndpoint.normalizeView(" xml "));
    }

    private XNode beanById(XNode beans, String id) {
        for (XNode bean : beans.childrenByTag("bean")) {
            if (id.equals(bean.attrText("id")))
                return bean;
        }
        return null;
    }

    private TestUserContext admin() {
        return new TestUserContext("beans-admin-" + userSeq.incrementAndGet(), "admin");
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
                "NopActuator__beans", request);
        context.getServiceContext().setUserContext(admin());
        return graphQLEngine.executeRpc(context);
    }
}
