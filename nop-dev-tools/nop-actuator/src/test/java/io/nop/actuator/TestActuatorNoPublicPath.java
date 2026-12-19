/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.auth.core.filter.AuthFilterConfig;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.xml.XNode;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reads the real auth-service bean XML (test-scope resource, no container) and proves that no actuator path is
 * public and that {@code /r/*} and {@code /graphql*} stay protected.
 */
public class TestActuatorNoPublicPath {
    private static final String RESOURCE = "_vfs/nop/auth/beans/auth-service.beans.xml";

    private static final List<String> ACTUATOR_PATHS = List.of(
            "/r/NopActuator__capabilities", "/r/NopActuator__models", "/r/NopActuator__model",
            "/r/NopActuator__beans", "/r/NopActuator__config", "/r/NopActuator__graphqlSchema",
            "/r/NopActuator__graphqlOperations", "/r/NopActuator__vfs");

    @Test
    public void testNoActuatorPathIsPublic() throws Exception {
        XNode beans = XNode.parse(readText());
        XNode filter = null;
        for (XNode bean : beans.childrenByTag("bean")) {
            if ("nopAuthFilterConfig".equals(bean.attrText("id"))) {
                filter = bean;
                break;
            }
        }
        assertNotNull(filter, "nopAuthFilterConfig bean must exist in " + RESOURCE);

        List<String> publicPaths = listValues(filter, "publicPaths");
        List<String> authPaths = listValues(filter, "authPaths");
        List<String> servicePaths = listValues(filter, "servicePaths");
        boolean defaultPublic = Boolean.parseBoolean(propertyValue(filter, "defaultPublic"));

        AuthFilterConfig config = new AuthFilterConfig();
        config.setPublicPaths(publicPaths);
        config.setAuthPaths(authPaths);
        config.setServicePaths(servicePaths);
        config.setDefaultPublic(defaultPublic);

        for (String actuatorPath : ACTUATOR_PATHS) {
            for (String publicPath : publicPaths) {
                assertFalse(publicPath.toLowerCase().contains("actuator"),
                        "public path must not mention actuator: " + publicPath);
                assertFalse(StringHelper.matchSimplePattern(actuatorPath, publicPath),
                        "public path must not match " + actuatorPath + ": " + publicPath);
            }
            assertFalse(config.isPublicPath(actuatorPath), "actuator REST path must not be public: " + actuatorPath);
        }

        assertTrue(authPaths.contains("/r/*"), "auth paths must protect /r/*: " + authPaths);
        assertTrue(authPaths.contains("/graphql*"), "auth paths must protect /graphql*: " + authPaths);
        assertTrue(servicePaths.contains("/r/*"), "service paths must protect /r/*: " + servicePaths);
        assertTrue(servicePaths.contains("/graphql*"), "service paths must protect /graphql*: " + servicePaths);

        assertFalse(config.isPublicPath("/graphql"), "graphql must not be public");
    }

    private String propertyValue(XNode filter, String name) {
        XNode property = filter.childWithAttr("name", name);
        assertNotNull(property, "property must exist: " + name);
        return property.attrText("value");
    }

    private List<String> listValues(XNode filter, String name) {
        XNode property = filter.childWithAttr("name", name);
        assertNotNull(property, "property must exist: " + name);
        XNode list = property.childByTag("list");
        assertNotNull(list, "list must exist under property: " + name);

        List<String> values = new ArrayList<>();
        for (XNode value : list.childrenByTag("value")) {
            String text = value.contentText();
            if (text != null && !text.isEmpty())
                values.add(text);
        }
        return values;
    }

    private String readText() throws Exception {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(RESOURCE)) {
            assertNotNull(in, "test-scope resource must exist: " + RESOURCE);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
