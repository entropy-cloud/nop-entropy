/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Dependency direction guard for the nop-constraint module
 * (design: {@code ai-dev/design/nop-constraint/01-architecture-baseline.md} section 8).
 *
 * <p>{@code nop-constraint} may only depend on nop-api-core / nop-commons / nop-core /
 * nop-xlang (plus test-scope junit). It must NOT depend on nop-orm, nop-app-* modules,
 * proof engines, or business modules. This test reads the module pom directly so a
 * forbidden dependency fails the build immediately.</p>
 */
public class TestConstraintDependencyGuard {

    private static final Pattern ARTIFACT_PATTERN = Pattern.compile(
            "<artifactId>([^<]+)</artifactId>");

    /**
     * Allowed io.github.entropy-cloud artifacts inside the nop-constraint pom itself.
     * The module's own artifactId and parent artifactId are also permitted.
     */
    private static final List<String> ALLOWED_ENTROPY_ARTIFACTS = List.of(
            "nop-kernel",          // parent
            "nop-constraint",      // self
            "nop-api-core",
            "nop-commons",
            "nop-core",
            "nop-xlang"
    );

    private Path modulePom() {
        // Resolve relative to this test's working directory: <repo-root>/nop-kernel/nop-constraint
        Path cwd = Paths.get("").toAbsolutePath();
        Path pom = cwd.resolve("pom.xml");
        if (Files.exists(pom) && cwd.getFileName().toString().equals("nop-constraint")) {
            return pom;
        }
        // Fall back to repo-root layout when tests run from another working directory.
        for (Path base = cwd; base != null; base = base.getParent()) {
            Path candidate = base.resolve("nop-kernel/nop-constraint/pom.xml");
            if (Files.exists(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("cannot locate nop-kernel/nop-constraint/pom.xml from " + cwd);
    }

    private List<String> declaredArtifacts() {
        String pomText;
        try {
            pomText = Files.readString(modulePom());
        } catch (IOException e) {
            throw new IllegalStateException("cannot read pom", e);
        }
        Matcher matcher = ARTIFACT_PATTERN.matcher(pomText);
        List<String> result = new java.util.ArrayList<>();
        while (matcher.find()) {
            result.add(matcher.group(1).trim());
        }
        return result;
    }

    private List<String> entropyArtifacts() {
        return declaredArtifacts().stream()
                .filter(a -> a.startsWith("nop-"))
                .toList();
    }

    @Test
    public void testPomExistsAndDeclaresDependencies() {
        List<String> artifacts = entropyArtifacts();
        assertFalse(artifacts.isEmpty(), "pom must be readable and declare nop-* artifacts");
        assertTrue(artifacts.contains("nop-constraint"), "self artifact must be present");
    }

    @Test
    public void testOnlyAllowedEntropyDependencies() {
        List<String> violations = entropyArtifacts().stream()
                .filter(a -> !ALLOWED_ENTROPY_ARTIFACTS.contains(a))
                .toList();
        assertTrue(violations.isEmpty(),
                () -> "nop-constraint must not depend on " + violations
                        + "; allowed: " + ALLOWED_ENTROPY_ARTIFACTS);
    }

    @Test
    public void testNoOrmOrBusinessDependency() {
        List<String> bannedPrefixes = List.of("nop-orm", "nop-app-", "nop-biz", "nop-auth",
                "nop-dao", "nop-wf", "nop-task", "nop-job", "nop-graph", "nop-stream",
                "nop-ai", "nop-report", "nop-rule", "nop-web", "nop-batch");
        List<String> violations = entropyArtifacts().stream()
                .filter(a -> bannedPrefixes.stream().anyMatch(a::startsWith))
                .toList();
        assertTrue(violations.isEmpty(),
                () -> "nop-constraint must not depend on orm/business modules: " + violations);
    }
}
