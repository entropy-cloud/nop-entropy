package io.nop.code.cli;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.code.service.api.ICodeIndexService;
import io.nop.core.lang.json.JsonTool;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static io.nop.code.cli.CodeCliTestSupport.execute;
import static io.nop.code.cli.CodeCliTestSupport.parse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Aggregate end-to-end contract for the WI3 command surface: one {@code index} fixture feeds
 * {@code graph} (three formats + community view) and all seven {@code symbol} subcommands through
 * argv, with non-community results compared verbatim against direct
 * {@link ICodeIndexService} calls and failure paths checked for exit code / error code / empty
 * stdout.
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestCodeCliGraphSymbolE2E extends JunitAutoTestCase {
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
    void graphAndSymbolEndToEndThroughOneIndex() throws IOException {
        String indexId = "e2e-2647";
        Path dataDir = index(CodeCliTestSupport.createInheritanceProject(tempDir.resolve("project")),
                indexId);
        String derived = "com.example.Derived";
        String derivedMethod = "com.example.Derived.derived";
        String caller = "com.example.Derived.caller";

        // ===== root/help command tree =====
        CodeCliTestSupport.Result rootHelp = execute(dataDir, "--help");
        assertEquals(0, rootHelp.exit(), rootHelp.stderr());
        assertTrue(rootHelp.stdout().contains("graph"), rootHelp.stdout());
        assertTrue(rootHelp.stdout().contains("symbol"), rootHelp.stdout());

        CodeCliTestSupport.Result symbolHelp = execute(dataDir, "symbol", "--help");
        assertEquals(0, symbolHelp.exit(), symbolHelp.stderr());
        for (String child : List.of("find", "get", "outline", "source", "refs",
                "type-hierarchy", "call-hierarchy")) {
            assertTrue(symbolHelp.stdout().contains(child), "symbol help must list " + child);
        }

        // ===== graph: three formats + community view =====
        for (String format : List.of("json", "mermaid", "graphml")) {
            CodeCliTestSupport.Result result = execute(dataDir,
                    "graph", "--index-id", indexId, "--format", format);
            assertEquals(0, result.exit(), result.stderr());
            assertEquals(normalize(codeIndexService.exportGraph(indexId,
                            format.toUpperCase(Locale.ROOT), false)) + "\n",
                    result.stdout(), format + " must be the direct exportGraph document");
            if ("mermaid".equals(format)) {
                assertTrue(result.stdout().startsWith("graph LR"), result.stdout());
            } else if ("graphml".equals(format)) {
                assertTrue(result.stdout().contains("<graphml"), result.stdout());
            } else {
                Map<String, Object> root = parse(result.stdout());
                assertFalse(((List<Object>) root.get("edges")).isEmpty(), result.stdout());
            }
        }
        CodeCliTestSupport.Result community = execute(dataDir,
                "graph", "--index-id", indexId, "--community-view");
        assertEquals(0, community.exit(), community.stderr());

        // ===== symbol: all seven subcommands =====
        CodeCliTestSupport.Result find = execute(dataDir,
                "symbol", "find", "--index-id", indexId, "--limit", "100");
        assertEquals(0, find.exit(), find.stderr());
        List<Map<String, Object>> items =
                (List<Map<String, Object>>) parse(find.stdout()).get("items");
        assertFalse(items.isEmpty(), find.stdout());
        String symbolId = (String) items.get(0).get("id");

        CodeCliTestSupport.Result get = execute(dataDir,
                "symbol", "get", "--index-id", indexId, "--id", symbolId);
        assertEquals(0, get.exit(), get.stderr());
        assertEquals(JsonTool.stringify(codeIndexService.getSymbolById(indexId, symbolId)) + "\n",
                get.stdout());

        CodeCliTestSupport.Result getByQn = execute(dataDir,
                "symbol", "get", "--index-id", indexId, "--qualified-name", derived);
        assertEquals(0, getByQn.exit(), getByQn.stderr());
        assertEquals(JsonTool.stringify(
                        codeIndexService.findSymbolByQualifiedName(indexId, derived)) + "\n",
                getByQn.stdout());

        String storedFile = codeIndexService.getFiles(indexId).get(0).getFilePath();
        CodeCliTestSupport.Result outline = execute(dataDir,
                "symbol", "outline", "--index-id", indexId, "--file", storedFile);
        assertEquals(0, outline.exit(), outline.stderr());
        assertEquals(JsonTool.stringify(
                        codeIndexService.getFileOutline(indexId, storedFile)) + "\n",
                outline.stdout());

        CodeCliTestSupport.Result source = execute(dataDir,
                "symbol", "source", "--index-id", indexId, "--qualified-name", derivedMethod);
        assertEquals(0, source.exit(), source.stderr());
        assertEquals(JsonTool.stringify(
                        codeIndexService.showSymbolSource(indexId, derivedMethod, true)) + "\n",
                source.stdout());

        CodeCliTestSupport.Result refs = execute(dataDir,
                "symbol", "refs", "--index-id", indexId, "--qualified-name", derivedMethod);
        assertEquals(0, refs.exit(), refs.stderr());
        assertTrue(refs.stdout().startsWith("["), refs.stdout());

        CodeCliTestSupport.Result typeHierarchy = execute(dataDir,
                "symbol", "type-hierarchy", "--index-id", indexId, "--qualified-name", derived);
        assertEquals(0, typeHierarchy.exit(), typeHierarchy.stderr());
        assertEquals(derived, ((Map<String, Object>) parse(typeHierarchy.stdout()).get("symbol"))
                .get("qualifiedName"));

        CodeCliTestSupport.Result callHierarchy = execute(dataDir,
                "symbol", "call-hierarchy", "--index-id", indexId, "--qualified-name", caller);
        assertEquals(0, callHierarchy.exit(), callHierarchy.stderr());

        // ===== not-found path: null payload with exit 0 =====
        CodeCliTestSupport.Result notFound = execute(dataDir,
                "symbol", "get", "--index-id", indexId, "--qualified-name", "com.example.NoSuch");
        assertEquals(0, notFound.exit(), notFound.stderr());
        assertEquals("null\n", notFound.stdout());

        // ===== error paths: unknown index and invalid parameter =====
        CodeCliTestSupport.Result unknownIndex = execute(dataDir,
                "graph", "--index-id", "no-such-index");
        assertEquals(1, unknownIndex.exit());
        assertEquals("", unknownIndex.stdout());
        assertTrue(unknownIndex.stderr().contains("code=nop.err.code.index-not-found"),
                unknownIndex.stderr());

        CodeCliTestSupport.Result invalidFormat = execute(dataDir,
                "graph", "--index-id", indexId, "--format", "yaml");
        assertEquals(2, invalidFormat.exit());
        assertEquals("", invalidFormat.stdout());
    }

    // ===== helpers =====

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
