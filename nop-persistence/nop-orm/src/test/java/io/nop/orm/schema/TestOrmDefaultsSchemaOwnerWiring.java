/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.orm.schema;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 静态接线断言：仲裁 bean 的声明属性与顺序，以及配置键常量在 Java 源码中的唯一声明。
 */
public class TestOrmDefaultsSchemaOwnerWiring {
    private static final String BEANS_RESOURCE = "/_vfs/nop/orm/beans/orm-defaults.beans.xml";

    @Test
    public void testArbiterBeanIsDeclaredBeforeBothInitializers() throws Exception {
        Element bean = findBean(beansDocument(), "nopSchemaOwnerArbiter");
        assertNotNull(bean, "arbiter bean must be declared in orm-defaults.beans.xml");
        assertEquals(SchemaOwnerArbiter.class.getName(), bean.getAttribute("class"));
        assertEquals("true", bean.getAttribute("ioc:force-init"));
        assertEquals(ISchemaOwnerResolver.class.getName(), bean.getAttribute("ioc:type"));

        Set<String> before = new LinkedHashSet<>(Arrays.asList(bean.getAttribute("ioc:before").split(",")));
        assertTrue(before.contains(SchemaOwnerArbiter.CLASS_INIT_DATABASE_SCHEMA),
                "arbiter must be created before the ORM schema initializer: " + before);
        assertTrue(before.contains(SchemaOwnerArbiter.CLASS_AUTO_UPGRADE_INITIALIZER),
                "arbiter must be created before the dbtool upgrade initializer: " + before);
    }

    @Test
    public void testSchemaOwnerKeyDeclaredOnceInJava() throws Exception {
        Path root = Paths.get("src/main/java");
        List<String> declaringFiles = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            files.filter(path -> path.toString().endsWith(".java")).sorted().forEach(path -> {
                try {
                    if (Files.readString(path, StandardCharsets.UTF_8).contains("\"nop.orm.schema-owner\""))
                        declaringFiles.add(root.relativize(path).toString().replace('\\', '/'));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
        assertEquals(java.util.Collections.singletonList("io/nop/orm/OrmConfigs.java"), declaringFiles,
                "nop.orm.schema-owner must have exactly one Java constant declaration (M10)");
    }

    @Test
    public void testResolutionExposesNoSetters() {
        for (Method method : SchemaOwnerResolution.class.getMethods()) {
            assertFalse(method.getName().startsWith("set"),
                    "read-only resolution must not expose a setter: " + method.getName());
        }
    }

    @Test
    public void testMigrationModuleCanResolveTheType() throws Exception {
        Path pom = Paths.get("../nop-db-migration/pom.xml");
        assertTrue(Files.exists(pom), "nop-db-migration pom must exist next to nop-orm: " + pom);
        assertTrue(Files.readString(pom, StandardCharsets.UTF_8).contains("<artifactId>nop-orm</artifactId>"),
                "nop-db-migration must depend on nop-orm so its startup bean can inject"
                        + " ISchemaOwnerResolver by type instead of re-evaluating the owner");
    }

    private Document beansDocument() throws Exception {
        try (InputStream in = getClass().getResourceAsStream(BEANS_RESOURCE)) {
            assertNotNull(in, "beans resource must be on the test classpath: " + BEANS_RESOURCE);
            return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(in);
        }
    }

    private static Element findBean(Document document, String id) {
        NodeList beans = document.getElementsByTagName("bean");
        for (int i = 0; i < beans.getLength(); i++) {
            Element bean = (Element) beans.item(i);
            if (id.equals(bean.getAttribute("id")))
                return bean;
        }
        return null;
    }
}
