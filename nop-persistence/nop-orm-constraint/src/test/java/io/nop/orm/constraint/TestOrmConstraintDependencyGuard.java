/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.orm.constraint;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Dependency direction guard for the nop-orm-constraint module (design
 * {@code ai-dev/design/nop-constraint/01-architecture-baseline.md} section 7): the module depends
 * on exactly nop-orm + nop-constraint (+ test-scope junit-jupiter), and nop-orm itself must NOT
 * reference nop-constraint. Reads the module poms directly so a violation fails the build.
 */
public class TestOrmConstraintDependencyGuard {

    private static final Pattern DEPENDENCY_BLOCK = Pattern.compile(
            "<dependency>(.*?)</dependency>", Pattern.DOTALL);
    private static final Pattern ARTIFACT_ID = Pattern.compile(
            "<artifactId>([^<]+)</artifactId>");
    private static final Pattern SCOPE = Pattern.compile(
            "<scope>([^<]+)</scope>");

    private static Path locate(Path relative) {
        for (Path base = Paths.get("").toAbsolutePath(); base != null; base = base.getParent()) {
            Path candidate = base.resolve(relative);
            if (Files.exists(candidate))
                return candidate;
        }
        throw new IllegalStateException("cannot locate " + relative + " from "
                + Paths.get("").toAbsolutePath());
    }

    private static List<Map<String, String>> dependencies(String xml) {
        List<Map<String, String>> result = new ArrayList<>();
        Matcher matcher = DEPENDENCY_BLOCK.matcher(xml);
        while (matcher.find()) {
            String block = matcher.group(1);
            Map<String, String> dep = new LinkedHashMap<>();
            Matcher artifact = ARTIFACT_ID.matcher(block);
            if (artifact.find())
                dep.put("artifactId", artifact.group(1));
            Matcher scope = SCOPE.matcher(block);
            dep.put("scope", scope.find() ? scope.group(1) : "compile");
            result.add(dep);
        }
        return result;
    }

    @Test
    public void testModulePomDependenciesAreExactlyOrmAndConstraint() throws IOException {
        String xml = Files.readString(locate(Paths.get("nop-persistence/nop-orm-constraint/pom.xml")));
        List<Map<String, String>> deps = dependencies(xml);

        List<Map<String, String>> compileDeps = deps.stream()
                .filter(d -> "compile".equals(d.get("scope"))).toList();
        assertEquals(List.of("nop-orm", "nop-constraint"),
                compileDeps.stream().map(d -> d.get("artifactId")).toList(),
                "compile dependencies must be exactly nop-orm then nop-constraint");

        List<Map<String, String>> testDeps = deps.stream()
                .filter(d -> "test".equals(d.get("scope"))).toList();
        assertEquals(List.of("junit-jupiter"),
                testDeps.stream().map(d -> d.get("artifactId")).toList(),
                "test dependencies must be exactly junit-jupiter");
    }

    @Test
    public void testModuleRegisteredInPersistenceReactor() throws IOException {
        String xml = Files.readString(locate(Paths.get("nop-persistence/pom.xml")));
        assertTrue(xml.contains("<module>nop-orm-constraint</module>"),
                "nop-orm-constraint must be registered in the nop-persistence reactor");
    }

    @Test
    public void testNopOrmDoesNotReferenceNopConstraint() throws IOException {
        String xml = Files.readString(locate(Paths.get("nop-persistence/nop-orm/pom.xml")));
        assertFalse(xml.contains("<artifactId>nop-constraint</artifactId>"),
                "nop-orm must not depend on nop-constraint (dependency direction: "
                        + "nop-orm-constraint -> nop-orm, nop-orm-constraint -> nop-constraint)");
    }
}
