/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.initialize.DbMigrationStartupInitializer;
import io.nop.orm.schema.ISchemaOwnerResolver;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Static wiring of the startup entry (Phase 4, D1/D8/D14): the module beans are
 * registered through the platform autoconfig mechanism, the startup bean is declared
 * with the startup switch (not the CLI switch), force-init and the ORM/dbtool/arbiter
 * ordering, the engine bean is lazy, and the old empty {@code ICoreInitializer} entry is
 * gone. The bean dependency types are asserted by reflection because this module has no
 * nop-ioc test dependency; the container-level assembly is Phase 6.
 */
class TestDbMigrationStartupWiring {

    private static final String STARTUP_BEAN_ID = "nopDbMigrationStartupInitializer";
    private static final String MODULE_BEANS_PATH = "/nop/db-migration/beans/default.beans.xml";

    @Test
    void testOldInitializerAndServiceRegistrationAreRemoved() throws IOException {
        Path root = TestZeroBareJdbcSourceScan.moduleRoot();

        assertFalse(Files.exists(root.resolve(
                        "src/main/java/io/nop/db/migration/initialize/DbMigrationInitializer.java")),
                "the empty ICoreInitializer is deleted");
        assertFalse(Files.exists(root.resolve(
                        "src/main/resources/META-INF/services/io.nop.core.initialize.ICoreInitializer")),
                "the service registration is deleted");

        List<String> implementations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root.resolve("src/main/java"))) {
            files.filter(Files::isRegularFile).sorted().forEach(path -> {
                try {
                    if (Files.readString(path, StandardCharsets.UTF_8).contains("implements ICoreInitializer")) {
                        implementations.add(root.relativize(path).toString());
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
        assertEquals(List.of(), implementations,
                "the module implements no core initializer any more: the startup entry is unique");
    }

    @Test
    void testStartupBeanDeclaration() throws Exception {
        Element startup = bean(STARTUP_BEAN_ID);

        assertEquals(DbMigrationStartupInitializer.class.getName(), startup.getAttribute("class"));
        assertEquals("true", startup.getAttribute("ioc:force-init"),
                "force-init is required or START_LAZY startup mode would not run the entry");

        List<String> after = Arrays.stream(startup.getAttribute("ioc:after").split(","))
                .map(String::trim).filter(value -> !value.isEmpty()).collect(Collectors.toList());
        assertTrue(after.containsAll(List.of(
                        "nopOrmSessionFactory",
                        "io.nop.orm.initialize.DataBaseSchemaInitializer",
                        "io.nop.dbtool.core.initialize.DataBaseUpgradeInitializer",
                        "nopSchemaOwnerArbiter")),
                "the startup entry runs after the ORM session factory, both schema initializers and the "
                        + "owner arbiter: " + after);

        NodeList conditions = startup.getElementsByTagName("if-property");
        assertEquals(1, conditions.getLength(), "exactly one condition");
        String name = ((Element) conditions.item(0)).getAttribute("name");
        assertEquals(MigrationEntryConfig.CONFIG_STARTUP_ENABLED, name);
        assertNotEquals(MigrationEntryConfig.CONFIG_ENABLED, name,
                "the startup entry has its own switch, independent of the CLI's enabled switch");
    }

    @Test
    void testEngineBeanIsLazyInit() throws Exception {
        assertEquals("true", bean("nopMigrationEngine").getAttribute("lazy-init"),
                "with the startup entry disabled no engine instance is created");
    }

    @Test
    void testAutoconfigRegistersTheModuleBeans() throws IOException {
        Path root = TestZeroBareJdbcSourceScan.moduleRoot();
        Path autoconfig = root.resolve("src/main/resources/_vfs/nop/autoconfig/nop-db-migration.beans");

        assertTrue(Files.isRegularFile(autoconfig), "the module beans must be discoverable: " + autoconfig);
        assertEquals(MODULE_BEANS_PATH, Files.readString(autoconfig, StandardCharsets.UTF_8).trim());
        assertTrue(Files.isRegularFile(root.resolve("src/main/resources/_vfs" + MODULE_BEANS_PATH)),
                "the autoconfig entry points at the existing module beans file");
    }

    @Test
    void testStartupBeanConsumesTheFacadeAndTheArbiterByType() throws Exception {
        Field engine = DbMigrationStartupInitializer.class.getDeclaredField("migrationEngine");
        assertEquals(IMigrationEngine.class, engine.getType(),
                "the startup entry depends on the facade, never the concrete engine");
        assertTrue(engine.isAnnotationPresent(Inject.class));
        assertFalse(Modifier.isPrivate(engine.getModifiers()),
                "NopIoC does not inject into private fields");

        Field owner = DbMigrationStartupInitializer.class.getDeclaredField("schemaOwnerResolver");
        assertEquals(ISchemaOwnerResolver.class, owner.getType(),
                "the startup entry consumes the arbiter's resolved owner, it never re-decides it");

        Method startup = DbMigrationStartupInitializer.class.getMethod("startup");
        assertTrue(startup.isAnnotationPresent(PostConstruct.class),
                "the entry runs as a bean lifecycle callback");
    }

    private static Element bean(String id) throws Exception {
        Path beansFile = TestZeroBareJdbcSourceScan.moduleRoot()
                .resolve("src/main/resources/_vfs" + MODULE_BEANS_PATH);
        Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(beansFile.toFile());
        NodeList beans = document.getElementsByTagName("bean");
        for (int i = 0; i < beans.getLength(); i++) {
            Element bean = (Element) beans.item(i);
            if (id.equals(bean.getAttribute("id"))) {
                return bean;
            }
        }
        throw new AssertionError("bean not declared: " + id + " in " + beansFile);
    }
}
