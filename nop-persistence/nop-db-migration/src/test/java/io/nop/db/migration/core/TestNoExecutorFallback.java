/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Structural proof that the legacy executor is not a second dispatch path (D1/D7):
 * only the transitional wrapper calls it, no class keeps an executor table, and
 * the IoC configuration has no executor map or property without a setter.
 */
class TestNoExecutorFallback {

    private static final Pattern EXECUTOR_CALL = Pattern.compile("\\bexecutor\\.execute\\s*\\(");
    private static final Pattern EXECUTOR_MAP = Pattern.compile(
            "Map\\s*<\\s*String\\s*,\\s*IChangeExecutor\\s*>");
    private static final Pattern EXECUTOR_TYPE = Pattern.compile("\\bIChangeExecutor\\b");

    @Test
    void testOnlyTheTransitionalWrapperCallsTheLegacyExecutor() throws Exception {
        List<String> callers = new ArrayList<>();
        for (Path file : mainSources()) {
            String masked = TestZeroBareJdbcSourceScan.mask(Files.readString(file, StandardCharsets.UTF_8));
            if (EXECUTOR_CALL.matcher(masked).find()) {
                callers.add(file.getFileName().toString());
            }
            assertFalse(EXECUTOR_MAP.matcher(masked).find(),
                    "no executor table may remain: " + file.getFileName());
        }
        assertTrue(callers.equals(List.of("ProbeHandler.java")),
                "only the test probe handler may call an executor, but callers were: " + callers);
    }

    @Test
    void theExecutorTypeIsConfinedToTheWrapperAndTheRegistrationSurface() throws Exception {
        List<String> offenders = new ArrayList<>();
        for (Path file : mainSources()) {
            String relative = TestZeroBareJdbcSourceScan.realSourceRoot().relativize(file)
                    .toString().replace('\\', '/');
            String masked = TestZeroBareJdbcSourceScan.mask(Files.readString(file, StandardCharsets.UTF_8));
            if (!EXECUTOR_TYPE.matcher(masked).find()) {
                continue;
            }
            boolean allowed = relative.startsWith("io/nop/db/migration/executor/")
                    || relative.equals("io/nop/db/migration/render/ProbeHandler.java")
                    || relative.equals("io/nop/db/migration/core/MigrationEngine.java")
                    || relative.equals("io/nop/db/migration/core/MigrationWriteEntryRegistry.java");
            if (!allowed) {
                offenders.add(relative);
            }
        }
        assertTrue(offenders.isEmpty(),
                "IChangeExecutor escaped its transitional/registration surface: " + offenders);
    }

    @Test
    void testLegacyExecutorContractOnlyKeepsTheProbeExecuteMethod() {
        List<String> methods = Arrays.stream(
                        io.nop.db.migration.executor.IChangeExecutor.class.getDeclaredMethods())
                .map(java.lang.reflect.Method::getName)
                .sorted()
                .distinct()
                .collect(Collectors.toList());
        assertTrue(methods.equals(List.of("execute")),
                "generateRollbackSql/supports are retired; the executor seam only executes probes: " + methods);
    }

    @Test
    void testBeansConfigHasNoExecutorTableAndEveryPropertyHasASetter() throws Exception {
        Path beansFile = TestZeroBareJdbcSourceScan.moduleRoot()
                .resolve("src/main/resources/_vfs/nop/db-migration/beans/default.beans.xml");
        String text = Files.readString(beansFile, StandardCharsets.UTF_8);
        assertFalse(text.contains("IChangeExecutor"), "the IoC config must not wire executors");
        assertFalse(text.contains("executors"), "the IoC config must not declare an executor table");

        Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(beansFile.toFile());
        NodeList beans = document.getElementsByTagName("bean");
        for (int i = 0; i < beans.getLength(); i++) {
            Element bean = (Element) beans.item(i);
            String className = bean.getAttribute("class");
            Class<?> beanClass = Class.forName(className);
            NodeList children = bean.getChildNodes();
            for (int j = 0; j < children.getLength(); j++) {
                Node node = children.item(j);
                if (node.getNodeType() != Node.ELEMENT_NODE || !"property".equals(node.getNodeName())) {
                    continue;
                }
                String property = ((Element) node).getAttribute("name");
                String setter = "set" + Character.toUpperCase(property.charAt(0)) + property.substring(1);
                assertTrue(Arrays.stream(beanClass.getMethods())
                                .anyMatch(method -> method.getName().equals(setter)
                                        && method.getParameterCount() == 1),
                        className + " has no " + setter + " for property " + property);
            }
        }
    }

    @Test
    void testOldSilentChangeTypeReturnsAreGone() throws Exception {
        Path engineSource = TestZeroBareJdbcSourceScan.realSourceRoot()
                .resolve("io/nop/db/migration/core/MigrationEngine.java");
        String masked = TestZeroBareJdbcSourceScan.mask(
                Files.readString(engineSource, StandardCharsets.UTF_8));
        assertFalse(masked.contains("changeType == null || changeType.isEmpty()"),
                "the old silent return on a blank change type must be deleted");
        assertFalse(Files.exists(engineSource.resolveSibling("MigrationExecutor.java")),
                "the second silent return lived in MigrationExecutor, which is deleted");
    }

    private static List<Path> mainSources() throws Exception {
        try (Stream<Path> files = Files.walk(TestZeroBareJdbcSourceScan.realSourceRoot())) {
            return files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .collect(Collectors.toList());
        }
    }
}
