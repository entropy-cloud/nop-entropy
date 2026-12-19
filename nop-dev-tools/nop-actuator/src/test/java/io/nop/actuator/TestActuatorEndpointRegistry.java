/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizMutation;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.actuator.endpoint.IActuatorEndpoint;
import io.nop.core.lang.xml.XNode;
import io.nop.autotest.junit.JunitBaseTestCase;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.actuator.ActuatorEndpointLayer.P0;
import static io.nop.actuator.ActuatorEndpointLayer.P1;
import static io.nop.actuator.ActuatorEndpointLayer.P2;
import static io.nop.actuator.ActuatorSensitivity.HIGH;
import static io.nop.actuator.ActuatorSensitivity.LOW;
import static io.nop.actuator.ActuatorSensitivity.MEDIUM;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Anti-drift test of the endpoint registry against design §6.3 and §4.5, plus negative proofs that the
 * validation method is not a no-op.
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
public class TestActuatorEndpointRegistry extends JunitBaseTestCase {
    private static final String BEANS_FILE = "_vfs/nop/actuator/beans/app-actuator.beans.xml";

    @Test
    public void testInventoryMatchesDesign() {
        List<ActuatorEndpointDescriptor> all = ActuatorEndpointRegistry.all();
        assertEquals(17, all.size());

        Set<String> expectedIds = Set.of("capabilities", "models", "model", "beans", "config", "graphqlSchema",
                "graphqlOperations", "vfs", "modules", "routes", "stats", "dumpManifest", "dump", "classpath",
                "deltaOverrides", "modelLineage", "gaps");
        assertEquals(expectedIds, ActuatorEndpointRegistry.ids());

        Set<String> seen = new HashSet<>();
        for (ActuatorEndpointDescriptor descriptor : all) {
            assertTrue(seen.add(descriptor.getId()), "duplicate id: " + descriptor.getId());
        }

        List<String> sortedIds = new ArrayList<>();
        all.forEach(d -> sortedIds.add(d.getId()));
        List<String> expectedSorted = new ArrayList<>(sortedIds);
        expectedSorted.sort(String::compareTo);
        assertEquals(expectedSorted, sortedIds, "inventory must be sorted by id");

        for (ActuatorEndpointDescriptor descriptor : all) {
            assertEquals(descriptor, ActuatorEndpointRegistry.get(descriptor.getId()));
            assertTrue(ActuatorEndpointRegistry.contains(descriptor.getId()));
        }
        assertNull(ActuatorEndpointRegistry.get("noSuchEndpoint"));
        assertFalse(ActuatorEndpointRegistry.contains("noSuchEndpoint"));
    }

    @Test
    public void testLayersMatchDesign() {
        Map<String, ActuatorEndpointLayer> expected = new LinkedHashMap<>();
        expected.put("capabilities", P0);
        expected.put("models", P0);
        expected.put("model", P0);
        expected.put("beans", P0);
        expected.put("config", P0);
        expected.put("graphqlSchema", P0);
        expected.put("graphqlOperations", P0);
        expected.put("vfs", P0);
        expected.put("modules", P1);
        expected.put("routes", P1);
        expected.put("stats", P1);
        expected.put("dumpManifest", P1);
        expected.put("dump", P1);
        expected.put("classpath", P1);
        expected.put("deltaOverrides", P2);
        expected.put("modelLineage", P2);
        expected.put("gaps", P2);

        for (Map.Entry<String, ActuatorEndpointLayer> entry : expected.entrySet()) {
            assertEquals(entry.getValue(), ActuatorEndpointRegistry.get(entry.getKey()).getLayer(),
                    "layer mismatch for " + entry.getKey());
        }
        assertEquals(8, count(P0));
        assertEquals(6, count(P1));
        assertEquals(3, count(P2));
    }

    @Test
    public void testSensitivitiesMatchDesign() {
        Map<String, ActuatorSensitivity> expected = new LinkedHashMap<>();
        expected.put("capabilities", LOW);
        expected.put("models", MEDIUM);
        expected.put("model", MEDIUM);
        expected.put("beans", HIGH);
        expected.put("config", HIGH);
        expected.put("graphqlSchema", MEDIUM);
        expected.put("graphqlOperations", MEDIUM);
        expected.put("vfs", MEDIUM);
        expected.put("modules", LOW);
        expected.put("routes", MEDIUM);
        expected.put("stats", HIGH);
        expected.put("dumpManifest", LOW);
        expected.put("dump", HIGH);
        expected.put("classpath", MEDIUM);
        expected.put("deltaOverrides", MEDIUM);
        expected.put("modelLineage", MEDIUM);
        expected.put("gaps", LOW);

        for (Map.Entry<String, ActuatorSensitivity> entry : expected.entrySet()) {
            assertEquals(entry.getValue(), ActuatorEndpointRegistry.get(entry.getKey()).getSensitivity(),
                    "sensitivity mismatch for " + entry.getKey());
        }
    }

    @Test
    public void testConfigKeysMatchDesignTable() {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("capabilities", "nop.actuator.endpoint.capabilities.enabled");
        expected.put("models", "nop.actuator.endpoint.models.enabled");
        expected.put("model", "nop.actuator.endpoint.model.enabled");
        expected.put("beans", "nop.actuator.endpoint.beans.enabled");
        expected.put("config", "nop.actuator.endpoint.config.enabled");
        expected.put("graphqlSchema", "nop.actuator.endpoint.graphql-schema.enabled");
        expected.put("graphqlOperations", "nop.actuator.endpoint.graphql-operations.enabled");
        expected.put("vfs", "nop.actuator.endpoint.vfs.enabled");
        expected.put("modules", "nop.actuator.endpoint.modules.enabled");
        expected.put("routes", "nop.actuator.endpoint.routes.enabled");
        expected.put("stats", "nop.actuator.endpoint.stats.enabled");
        expected.put("dumpManifest", "nop.actuator.endpoint.dump-manifest.enabled");
        expected.put("dump", "nop.actuator.endpoint.dump.enabled");
        expected.put("classpath", "nop.actuator.endpoint.classpath.enabled");
        expected.put("deltaOverrides", "nop.actuator.endpoint.delta-overrides.enabled");
        expected.put("modelLineage", "nop.actuator.endpoint.model-lineage.enabled");
        expected.put("gaps", "nop.actuator.endpoint.gaps.enabled");

        Set<String> actualKeys = new HashSet<>();
        for (ActuatorEndpointDescriptor descriptor : ActuatorEndpointRegistry.all()) {
            assertEquals(expected.get(descriptor.getId()), descriptor.getConfigKey(),
                    "config key mismatch for " + descriptor.getId());
            assertEquals("nop.actuator.endpoint." + ActuatorConstants.toKebabCase(descriptor.getId()) + ".enabled",
                    descriptor.getConfigKey());
            actualKeys.add(descriptor.getConfigKey());
        }
        assertEquals(new HashSet<>(expected.values()), actualKeys);
    }

    @Test
    public void testDescriptionsAreNonEmptyAndUnique() {
        Set<String> descriptions = new HashSet<>();
        for (ActuatorEndpointDescriptor descriptor : ActuatorEndpointRegistry.all()) {
            assertNotNull(descriptor.getDescription());
            assertFalse(descriptor.getDescription().trim().isEmpty());
            assertFalse(descriptor.getDescription().contains("\n"), "description must be a single line");
            assertTrue(descriptions.add(descriptor.getDescription()),
                    "duplicate description: " + descriptor.getDescription());
        }
    }

    @Test
    public void testKebabCaseConversion() {
        assertEquals("graphql-schema", ActuatorConstants.toKebabCase("graphqlSchema"));
        assertEquals("dump-manifest", ActuatorConstants.toKebabCase("dumpManifest"));
        assertEquals("delta-overrides", ActuatorConstants.toKebabCase("deltaOverrides"));
        assertEquals("model-lineage", ActuatorConstants.toKebabCase("modelLineage"));
        assertEquals("vfs", ActuatorConstants.toKebabCase("vfs"));
    }

    @Test
    public void testProductionEndpointBeansAreOneToOne() throws Exception {
        Map<String, IActuatorEndpoint> endpointBeans =
                BeanContainer.instance().getBeansOfType(IActuatorEndpoint.class);
        assertEquals(8, endpointBeans.size(), "exactly the 8 P0 endpoints must be instantiated");

        Set<String> p0Ids = new HashSet<>();
        for (ActuatorEndpointDescriptor descriptor : ActuatorEndpointRegistry.all()) {
            if (descriptor.getLayer() == P0)
                p0Ids.add(descriptor.getId());
        }
        assertEquals(8, p0Ids.size());

        Map<String, Integer> seen = new LinkedHashMap<>();
        for (Map.Entry<String, IActuatorEndpoint> entry : endpointBeans.entrySet()) {
            String endpointId = entry.getValue().getEndpointId();
            assertTrue(p0Ids.contains(endpointId),
                    "no P1/P2 endpoint may be instantiated, found: " + endpointId);
            seen.merge(endpointId, 1, Integer::sum);

            Class<?> clazz = BeanContainer.instance().getBeanClass(entry.getKey());
            assertTrue(IActuatorEndpoint.class.isAssignableFrom(clazz));
            BizModel bizModel = clazz.getAnnotation(BizModel.class);
            assertNotNull(bizModel, "endpoint class must be a BizModel: " + clazz.getName());
            assertEquals("NopActuator", bizModel.value());

            int queries = 0;
            int mutations = 0;
            for (Method method : clazz.getDeclaredMethods()) {
                if (method.getAnnotation(BizQuery.class) != null) {
                    queries++;
                    assertEquals(endpointId, method.getName(), "the query name must be the endpoint id");
                    Auth auth = method.getAnnotation(Auth.class);
                    assertNotNull(auth, "endpoint query must declare @Auth");
                    assertEquals("admin,nop-admin", auth.roles());
                }
                if (method.getAnnotation(BizMutation.class) != null)
                    mutations++;
            }
            assertEquals(1, queries, "exactly one @BizQuery named after the endpoint id");
            assertEquals(0, mutations, "actuator endpoints are read only");
        }
        for (String id : p0Ids) {
            assertEquals(1, seen.getOrDefault(id, 0), "each P0 id must have exactly one bean: " + id);
        }
    }

    @Test
    public void testProductionBeansFileConditions() throws Exception {
        XNode beans = XNode.parse(readBeansFile());

        int endpointBeans = 0;
        for (XNode bean : beans.childrenByTag("bean")) {
            String className = bean.attrText("class");
            if (className == null)
                continue;
            Class<?> clazz = Class.forName(className, false, getClass().getClassLoader());
            if (!IActuatorEndpoint.class.isAssignableFrom(clazz))
                continue;
            endpointBeans++;

            String beanId = bean.attrText("id");
            String endpointId = null;
            for (Method method : clazz.getDeclaredMethods()) {
                if (method.getAnnotation(BizQuery.class) != null)
                    endpointId = method.getName();
            }
            assertNotNull(endpointId, "endpoint class must declare one @BizQuery: " + className);
            ActuatorEndpointDescriptor descriptor = ActuatorEndpointRegistry.get(endpointId);
            assertNotNull(descriptor, "unknown endpoint: " + endpointId);
            assertEquals(P0, descriptor.getLayer());
            assertTrue(beanId.startsWith("nopActuator"), "bean id convention: " + beanId);

            XNode condition = bean.childByTag("ioc:condition");
            assertNotNull(condition, "endpoint bean must be L2+L3 gated: " + beanId);
            XNode onBean = condition.childByTag("on-bean");
            assertNotNull(onBean);
            assertEquals("nopActuatorRuntime", onBean.contentText());
            XNode ifProperty = condition.childByTag("if-property");
            assertNotNull(ifProperty);
            assertEquals(descriptor.getConfigKey(), ifProperty.attrText("name"));
            assertFalse(ifProperty.attrBoolean("enableIfMissing"),
                    "missing configuration must mean disabled");
        }
        assertEquals(8, endpointBeans);
    }

    @Test
    public void testValidateAcceptsCanonicalInventory() {
        ActuatorEndpointRegistry.validate(ActuatorEndpointRegistry.all());
    }

    @Test
    public void testValidateRejectsDuplicateId() {
        List<ActuatorEndpointDescriptor> descriptors = new ArrayList<>(ActuatorEndpointRegistry.all());
        descriptors.add(descriptors.get(0));
        NopException e = assertThrows(NopException.class, () -> ActuatorEndpointRegistry.validate(descriptors));
        assertEquals("nop.err.actuator.invalid-argument", e.getErrorCode());
        assertTrue(String.valueOf(e.getParam("detail")).contains("duplicate endpoint id"));
    }

    @Test
    public void testValidateRejectsUnknownId() {
        List<ActuatorEndpointDescriptor> descriptors = new ArrayList<>(ActuatorEndpointRegistry.all());
        descriptors.add(new ActuatorEndpointDescriptor("unknownEndpoint", P0, LOW, "unknown endpoint",
                ActuatorConstants.endpointConfigKey("unknownEndpoint")));
        NopException e = assertThrows(NopException.class, () -> ActuatorEndpointRegistry.validate(descriptors));
        assertEquals("nop.err.actuator.invalid-argument", e.getErrorCode());
        assertTrue(String.valueOf(e.getParam("detail")).contains("unknown endpoint id"));
    }

    @Test
    public void testValidateRejectsConfigKeyMismatch() {
        List<ActuatorEndpointDescriptor> descriptors = new ArrayList<>(ActuatorEndpointRegistry.all());
        ActuatorEndpointDescriptor first = descriptors.get(0);
        descriptors.set(0, new ActuatorEndpointDescriptor(first.getId(), first.getLayer(), first.getSensitivity(),
                first.getDescription(), "nop.actuator.endpoint.wrong.enabled"));
        NopException e = assertThrows(NopException.class, () -> ActuatorEndpointRegistry.validate(descriptors));
        assertEquals("nop.err.actuator.invalid-argument", e.getErrorCode());
        assertTrue(String.valueOf(e.getParam("detail")).contains("config key mismatch"));
    }

    private long count(ActuatorEndpointLayer layer) {
        return ActuatorEndpointRegistry.all().stream().filter(d -> d.getLayer() == layer).count();
    }

    private String readBeansFile() throws Exception {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(BEANS_FILE)) {
            assertNotNull(in, "beans file must exist on the classpath: " + BEANS_FILE);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
