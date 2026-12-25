/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Architecture gate A-PACKAGE: layered package rules plus a shrink-only edge ratchet.
 *
 * <p>Nodes are normalized to the first segment after the module package
 * ({@code io.nop.db.migration}); the module root itself is {@code <root>} and {@code _gen}
 * collapses into its parent package. Imports (not same-package references) define edges.
 *
 * <p>Hard rules H1-H6 are checked on the live graph. The complete edge set is frozen in
 * {@link #FROZEN_EDGES}: it may only shrink, and a removed edge fails until the ratchet is
 * updated in the same change. No acyclicity is asserted, because the module currently has
 * legitimate cycles and package restructuring is out of scope.
 *
 * <p>Red proofs run on synthetic trees in {@code @TempDir}: a new edge, a removed edge,
 * a hard-rule violation and a cross-gate {@code _gen} reference each fail.
 */
class TestModulePackageBoundaries {

    static final String MODULE_ROOT = "io.nop.db.migration";

    /** Complete 2026-12-23 edge set: only removal is allowed, never addition. */
    static final Set<String> FROZEN_EDGES = Set.of(
            "api->core", "api->ledger", "api->model",
            "core-><root>", "core->api", "core->entity", "core->executor", "core->ledger",
            "core->model", "core->precondition", "core->render",
            "diff-><root>", "diff->api", "diff->executor", "diff->model",
            "executor-><root>", "executor->api", "executor->core", "executor->model",
            "executor->render", "executor->sdk",
            "gen->executor", "gen->model",
            "initialize-><root>", "initialize->api", "initialize->core",
            "ledger-><root>", "ledger->core", "ledger->entity", "ledger->model",
            "model-><root>",
            "precondition-><root>", "precondition->core", "precondition->model",
            "render-><root>", "render->api", "render->core", "render->executor", "render->model",
            "sdk-><root>", "sdk->core");

    /** H1-H5: source package -> packages it must not depend on. */
    static final Map<String, Set<String>> HARD_RULES = Map.of(
            "model", Set.of("core", "render", "executor", "ledger", "precondition", "sdk", "gen",
                    "initialize", "entity", "api"),
            "api", Set.of("render", "executor", "initialize", "gen"),
            "sdk", Set.of("render", "executor", "ledger"),
            "precondition", Set.of("render", "executor", "ledger"),
            "gen", Set.of("core", "ledger", "render"),
            "diff", Set.of("core", "ledger", "render", "precondition", "sdk",
                "initialize", "entity", "gen"));

    @Test
    void testHardRulesAndEdgeRatchet() throws Exception {
        Graph graph = analyze(TestZeroBareJdbcSourceScan.realSourceRoot());

        assertCoverage(graph);
        assertHardRules(graph);
        assertRatchet(graph);
    }

    @Test
    void testSyntheticNewEdgeFails() throws Exception {
        Graph graph = analyze(syntheticTree(Map.of(
                "io/nop/db/migration/initialize/A.java", importing("initialize", "ledger"))));

        assertHardRules(graph);
        AssertionError error = assertThrows(AssertionError.class, () -> assertRatchet(graph));
        assertTrue(error.getMessage().contains("initialize->ledger"), error.getMessage());
    }

    @Test
    void testSyntheticRemovedEdgeWithoutRatchetUpdateFails() throws Exception {
        Graph graph = analyze(syntheticTree(Map.of(
                "io/nop/db/migration/api/A.java", importing("api", "model"))));

        AssertionError error = assertThrows(AssertionError.class, () -> assertRatchet(graph));
        assertTrue(error.getMessage().contains("api->core"), error.getMessage());
    }

    @Test
    void testSyntheticHardRuleViolationFails() throws Exception {
        Graph graph = analyze(syntheticTree(Map.of(
                "io/nop/db/migration/model/A.java", importing("model", "core"))));

        AssertionError error = assertThrows(AssertionError.class, () -> assertHardRules(graph));
        assertTrue(error.getMessage().contains("model->core"), error.getMessage());
    }

    @Test
    void testSyntheticCrossGateGeneratedReferenceFails() throws Exception {
        Graph graph = analyze(syntheticTree(Map.of(
                "io/nop/db/migration/render/A.java",
                "package io.nop.db.migration.render;\n\n"
                        + "import io.nop.db.migration.model._gen._DbMigrationModel;\n\n"
                        + "class A {\n}\n")));

        AssertionError error = assertThrows(AssertionError.class, () -> assertHardRules(graph));
        assertTrue(error.getMessage().contains("model._gen"), error.getMessage());
    }

    @Test
    void testSyntheticGenSourceMayOnlyUseItsGatePackageAndRoot() throws Exception {
        Graph ok = analyze(syntheticTree(Map.of(
                "io/nop/db/migration/model/_gen/_A.java",
                "package io.nop.db.migration.model._gen;\n\n"
                        + "import io.nop.db.migration.model.DbMigrationModel;\n"
                        + "import io.nop.db.migration.DbMigrationErrors;\n\n"
                        + "class _A {\n}\n")));
        assertHardRules(ok);

        Graph bad = analyze(syntheticTree(Map.of(
                "io/nop/db/migration/model/_gen/_B.java",
                "package io.nop.db.migration.model._gen;\n\n"
                        + "import io.nop.db.migration.core.MigrationEngine;\n\n"
                        + "class _B {\n}\n")));
        AssertionError error = assertThrows(AssertionError.class, () -> assertHardRules(bad));
        assertTrue(error.getMessage().contains("model._gen -> io.nop.db.migration.core"),
                error.getMessage());
    }

    @Test
    void testCoverageFailsForAnEmptyTree(@TempDir Path emptyDir) throws Exception {
        Graph empty = analyze(emptyDir);

        assertEquals(0, empty.files.size());
        assertThrows(AssertionError.class, () -> assertCoverage(empty));
    }

    // ------------------------------------------------------------------
    // Assertions
    // ------------------------------------------------------------------

    static void assertCoverage(Graph graph) {
        assertFalse(graph.files.isEmpty(), "the gate scanned no files under " + graph.root);
        assertTrue(graph.files.size() >= 200,
                "the gate must scan the whole main source tree, but saw only " + graph.files.size()
                        + " files under " + graph.root);
        assertEquals(longCount(graph.root), graph.files.size());
        assertFalse(graph.edges.isEmpty(), "the gate found no package edges");
        assertTrue(graph.edges.contains("render->executor"),
                "the known render -> executor edge must be observable");
        assertTrue(graph.edges.contains("precondition-><root>"),
                "the precondition read-only ledger view must live in the module root package");
        assertTrue(graph.nodes.contains("<root>"), "the module root must be a node");
    }

    private static long longCount(Path root) {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .count();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static void assertHardRules(Graph graph) {
        List<String> problems = new ArrayList<>();
        for (String edge : graph.edges) {
            String from = edge.substring(0, edge.indexOf("->"));
            String to = edge.substring(edge.indexOf("->") + 2);
            if (HARD_RULES.getOrDefault(from, Set.of()).contains(to)) {
                problems.add("hard rule violated: " + edge);
            }
        }
        for (RawImport raw : graph.rawImports) {
            String source = raw.sourcePackage();
            String target = raw.targetPackage();
            String sourceGen = generatedGate(source);
            String targetGen = generatedGate(target);
            if (targetGen != null && target.startsWith(MODULE_ROOT)) {
                if (!source.equals(targetGen) && !source.startsWith(targetGen + "._gen")) {
                    problems.add("generated package may only be referenced by its gate package: "
                            + source + " -> " + target + " (" + raw.file() + ")");
                }
            } else if (sourceGen != null && target.startsWith(MODULE_ROOT)) {
                boolean ownGate = target.equals(sourceGen) || target.startsWith(sourceGen + ".");
                boolean root = target.equals(MODULE_ROOT);
                if (!ownGate && !root) {
                    problems.add("generated source may only depend on its gate package and root: "
                            + source + " -> " + target + " (" + raw.file() + ")");
                }
            }
        }
        assertTrue(problems.isEmpty(),
                "package boundary violated:\n" + String.join("\n", new TreeSet<>(problems)));
    }

    static void assertRatchet(Graph graph) {
        Set<String> added = new TreeSet<>(graph.edges);
        added.removeAll(FROZEN_EDGES);
        Set<String> removed = new TreeSet<>(FROZEN_EDGES);
        removed.removeAll(graph.edges);
        assertTrue(added.isEmpty(),
                "new package dependency edges are forbidden (the ratchet only shrinks): " + added);
        assertTrue(removed.isEmpty(),
                "package dependency edges disappeared; update FROZEN_EDGES in the same change: "
                        + removed);
    }

    private static String generatedGate(String packageName) {
        int index = packageName.indexOf("._gen");
        if (index < 0) {
            return null;
        }
        return packageName.substring(0, index);
    }

    // ------------------------------------------------------------------
    // Graph analysis
    // ------------------------------------------------------------------

    static Graph analyze(Path root) throws IOException {
        List<Path> files;
        try (Stream<Path> stream = Files.walk(root)) {
            files = stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .collect(Collectors.toList());
        }

        Set<String> nodes = new LinkedHashSet<>();
        Set<String> edges = new TreeSet<>();
        Set<RawImport> rawImports = new LinkedHashSet<>();
        for (Path file : files) {
            String source = Files.readString(file, StandardCharsets.UTF_8);
            String masked = TestZeroBareJdbcSourceScan.mask(source);
            String filePackage = packageOf(masked);
            if (filePackage == null) {
                continue;
            }
            String fileNode = normalize(filePackage);
            if (fileNode != null) {
                nodes.add(fileNode);
            }
            Matcher imports = Pattern.compile(
                    "^\\s*import\\s+(?:static\\s+)?([\\w.$*]+)\\s*;", Pattern.MULTILINE).matcher(masked);
            while (imports.find()) {
                String targetPackage = packageOfImport(imports.group(1));
                if (targetPackage == null) {
                    continue;
                }
                rawImports.add(new RawImport(filePackage, targetPackage,
                        root.relativize(file).toString().replace('\\', '/')));
                String sourceNode = normalize(filePackage);
                String targetNode = normalize(targetPackage);
                if (sourceNode != null && targetNode != null && !sourceNode.equals(targetNode)) {
                    edges.add(sourceNode + "->" + targetNode);
                }
            }
        }
        return new Graph(root, files, nodes, edges, rawImports);
    }

    static String packageOf(String masked) {
        Matcher matcher = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE)
                .matcher(masked);
        return matcher.find() ? matcher.group(1) : null;
    }

    static String packageOfImport(String imported) {
        String[] parts = imported.split("\\.");
        int length = parts.length;
        if (length == 0) {
            return null;
        }
        if (parts[length - 1].equals("*")) {
            length--;
        } else if (parts[length - 1].isEmpty()
                || Character.isUpperCase(parts[length - 1].charAt(0))) {
            length--;
        }
        while (length > 0 && Character.isUpperCase(parts[length - 1].charAt(0))) {
            length--;
        }
        if (length == 0) {
            return null;
        }
        return String.join(".", java.util.Arrays.copyOf(parts, length));
    }

    static String normalize(String packageName) {
        if (packageName.equals(MODULE_ROOT)) {
            return "<root>";
        }
        if (!packageName.startsWith(MODULE_ROOT + ".")) {
            return null;
        }
        return packageName.substring(MODULE_ROOT.length() + 1).split("\\.")[0];
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static String importing(String fromPackage, String toPackage) {
        return "package " + MODULE_ROOT + "." + fromPackage + ";\n\n"
                + "import " + MODULE_ROOT + "." + toPackage + ".Target;\n\n"
                + "class A {\n}\n";
    }

    private static Path syntheticTree(Map<String, String> files) throws IOException {
        Path root = Files.createTempDirectory("wi10-package-fixture");
        for (Map.Entry<String, String> entry : files.entrySet()) {
            Path file = root.resolve(entry.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, entry.getValue(), StandardCharsets.UTF_8);
        }
        return root;
    }

    record RawImport(String sourcePackage, String targetPackage, String file) {
    }

    static final class Graph {
        final Path root;
        final List<Path> files;
        final Set<String> nodes;
        final Set<String> edges;
        final Set<RawImport> rawImports;

        Graph(Path root, List<Path> files, Set<String> nodes, Set<String> edges,
              Set<RawImport> rawImports) {
            this.root = root;
            this.files = files;
            this.nodes = nodes;
            this.edges = edges;
            this.rawImports = rawImports;
        }
    }
}
