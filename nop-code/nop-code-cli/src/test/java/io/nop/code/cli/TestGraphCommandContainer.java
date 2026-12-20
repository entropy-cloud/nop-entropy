package io.nop.code.cli;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.service.api.ICodeIndexService;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static io.nop.code.cli.CodeCliTestSupport.execute;
import static io.nop.code.cli.CodeCliTestSupport.parse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Container test for the {@code graph} command with the real service bean on a temporary H2
 * database, driven through the root command at argv level.
 *
 * <p>Snapshot mode stays at the default CHECKING and the snapshot directory is redirected to
 * {@code target/_cases}. Non-community documents are compared byte-for-byte with a direct
 * {@link ICodeIndexService#exportGraph(String, String, boolean)} call; the community view is only
 * checked for structural invariants because Leiden is randomized.
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestGraphCommandContainer extends JunitAutoTestCase {
    @TempDir
    Path tempDir;

    @Inject
    ICodeIndexService codeIndexService;

    @Override
    public File getCasesDir() {
        return new File(getTargetDir(), "_cases");
    }

    @Test
    @SuppressWarnings("unchecked")
    void graphFormatsThroughArgvMatchDirectExport() throws IOException {
        String indexId = "graph-fmt";
        Path dataDir = indexFixture(indexId);
        Set<String> symbolIds = codeIndexService
                .findSymbolsPage(indexId, null, null, null, 0, 1000)
                .getItems().stream().map(CodeSymbol::getId).collect(Collectors.toSet());
        assertFalse(symbolIds.isEmpty(), "the fixture must produce symbols");

        for (String format : List.of("json", "mermaid", "graphml")) {
            CodeCliTestSupport.Result result = execute(dataDir,
                    "graph", "--index-id", indexId, "--format", format);

            assertEquals(0, result.exit(), result.stderr());
            assertTrue(result.stdout().endsWith("\n"), result.stdout());
            assertFalse(result.stdout().endsWith("\n\n"), "exactly one trailing newline expected");
            String direct = codeIndexService.exportGraph(indexId,
                    format.toUpperCase(Locale.ROOT), false);
            assertEquals(normalize(direct) + "\n", result.stdout(),
                    format + " output must be the direct exportGraph document verbatim");

            if ("json".equals(format)) {
                Map<String, Object> root = parse(result.stdout());
                assertEquals(Set.of("nodes", "edges"), root.keySet());
                List<Map<String, Object>> nodes = (List<Map<String, Object>>) root.get("nodes");
                List<Map<String, Object>> edges = (List<Map<String, Object>>) root.get("edges");
                assertFalse(edges.isEmpty(), "the fixture has call edges");
                for (Map<String, Object> node : nodes) {
                    assertTrue(symbolIds.contains((String) node.get("id")),
                            "node id must be a symbol id of the index: " + node.get("id"));
                }
            } else if ("mermaid".equals(format)) {
                assertTrue(result.stdout().startsWith("graph LR"), result.stdout());
                assertTrue(result.stdout().contains("-->"), result.stdout());
            } else {
                assertTrue(result.stdout().contains("<graphml"), result.stdout());
                assertTrue(result.stdout().contains("<node id="), result.stdout());
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void communityViewThroughArgvKeepsStructure() throws IOException {
        String indexId = "graph-comm";
        Path dataDir = indexFixture(indexId);

        CodeCliTestSupport.Result result = execute(dataDir,
                "graph", "--index-id", indexId, "--community-view");

        assertEquals(0, result.exit(), result.stderr());
        Map<String, Object> root = parse(result.stdout());
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) root.get("nodes");
        List<Map<String, Object>> edges = (List<Map<String, Object>>) root.get("edges");
        assertFalse(nodes.isEmpty(), "a graph with at least two symbols must produce communities");
        Set<String> communityIds = nodes.stream()
                .map(node -> (String) node.get("id")).collect(Collectors.toSet());
        for (Map<String, Object> node : nodes) {
            assertTrue(((String) node.get("id")).startsWith("comm_"), node.toString());
            assertTrue(((Number) node.get("size")).intValue() > 0, node.toString());
        }
        for (Map<String, Object> edge : edges) {
            assertTrue(communityIds.contains((String) edge.get("source")), edge.toString());
            assertTrue(communityIds.contains((String) edge.get("target")), edge.toString());
        }

        for (String format : List.of("mermaid", "graphml")) {
            CodeCliTestSupport.Result view = execute(dataDir,
                    "graph", "--index-id", indexId, "--format", format, "--community-view");
            assertEquals(0, view.exit(), view.stderr());
            assertTrue(view.stdout().contains("comm_"), view.stdout());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void emptyCallGraphIsAValidDocumentThroughArgv() throws IOException {
        String indexId = "graph-empty";
        Path project = tempDir.resolve("empty-project");
        Path src = project.resolve("src/main/java/com/example");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Solo.java"), """
                package com.example;

                public class Solo {
                    public int value = 1;
                }
                """);
        Path dataDir = index(project, indexId);

        CodeCliTestSupport.Result json = execute(dataDir,
                "graph", "--index-id", indexId, "--format", "json");
        assertEquals(0, json.exit(), json.stderr());
        Map<String, Object> root = parse(json.stdout());
        assertEquals(List.of(), root.get("nodes"));
        assertEquals(List.of(), root.get("edges"));

        CodeCliTestSupport.Result mermaid = execute(dataDir,
                "graph", "--index-id", indexId, "--format", "mermaid");
        assertEquals(0, mermaid.exit(), mermaid.stderr());
        assertEquals("graph LR\n", mermaid.stdout());

        CodeCliTestSupport.Result graphml = execute(dataDir,
                "graph", "--index-id", indexId, "--format", "graphml");
        assertEquals(0, graphml.exit(), graphml.stderr());
        assertTrue(graphml.stdout().contains("<graphml"), graphml.stdout());
        assertFalse(graphml.stdout().contains("<node id="), graphml.stdout());

        CodeCliTestSupport.Result community = execute(dataDir,
                "graph", "--index-id", indexId, "--community-view");
        assertEquals(0, community.exit(), community.stderr());
    }

    @Test
    void moduleRootHasNoCasesDir() {
        File moduleRoot = new File(getTargetDir(), "..");
        assertFalse(new File(moduleRoot, "_cases").exists(),
                "snapshot cases must stay under target/_cases");
    }

    // ===== helpers =====

    private Path indexFixture(String indexId) throws IOException {
        return index(CodeCliTestSupport.createCallProject(tempDir.resolve("project")), indexId);
    }

    private Path index(Path project, String indexId) {
        Path dataDir = tempDir.resolve("data");
        CodeCliTestSupport.Result indexed = execute(dataDir,
                "index", "--project", project.toString(), "--index-id", indexId);
        assertEquals(0, indexed.exit(), indexed.stderr());
        return dataDir;
    }

    private static String normalize(String document) {
        return CliCommandSupport.stripTrailingNewlines(document);
    }
}
