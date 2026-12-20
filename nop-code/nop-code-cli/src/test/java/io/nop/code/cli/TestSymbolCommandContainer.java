package io.nop.code.cli;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.PageBean;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.code.api.dto.ReferenceDTO;
import io.nop.code.api.dto.SymbolSourceDTO;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.service.api.ICodeIndexService;
import io.nop.core.lang.json.JsonTool;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static io.nop.code.cli.CodeCliTestSupport.execute;
import static io.nop.code.cli.CodeCliTestSupport.parse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Container test for the {@code symbol} query subcommands with the real service bean on a
 * temporary H2 database, driven through the root command at argv level.
 *
 * <p>Every payload is compared with a direct {@link ICodeIndexService} call, not just the exit
 * code. Queries without an ORDER BY are sorted before comparison. Snapshot mode stays at the
 * default CHECKING and the snapshot directory is redirected to {@code target/_cases}.
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestSymbolCommandContainer extends JunitAutoTestCase {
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
    void symbolQueriesThroughArgvMatchDirectService() throws IOException {
        String indexId = "sym-c1";
        Path dataDir = index(CodeCliTestSupport.createJavaProject(tempDir.resolve("project")), indexId);
        String helloAdd = "com.example.Hello.add";

        // ===== find: PageBean payload, items/total/offset/limit =====
        PageBean<CodeSymbol> directFind = codeIndexService
                .findSymbolsPage(indexId, "add", null, null, 0, 20);
        CodeCliTestSupport.Result find = execute(dataDir,
                "symbol", "find", "--index-id", indexId, "--query", "add");
        assertEquals(0, find.exit(), find.stderr());
        Map<String, Object> cliFind = parse(find.stdout());
        Map<String, Object> directFindMap = parse(JsonTool.stringify(directFind));
        assertEquals(sortedById(directFindMap.get("items")), sortedById(cliFind.get("items")));
        assertEquals(((Number) directFindMap.get("total")).longValue(),
                ((Number) cliFind.get("total")).longValue());
        assertEquals(0, ((Number) cliFind.get("offset")).longValue());
        assertEquals(20, ((Number) cliFind.get("limit")).intValue());
        List<Map<String, Object>> foundItems = (List<Map<String, Object>>) cliFind.get("items");
        assertFalse(foundItems.isEmpty(), "the fixture must match at least one symbol");

        CodeCliTestSupport.Result kindFind = execute(dataDir,
                "symbol", "find", "--index-id", indexId, "--kind", "method", "--limit", "5");
        assertEquals(0, kindFind.exit(), kindFind.stderr());
        for (Map<String, Object> item : (List<Map<String, Object>>) parse(kindFind.stdout()).get("items")) {
            assertEquals("METHOD", item.get("kind"), item.toString());
        }

        // ===== get: --id and --qualified-name =====
        String symbolId = (String) foundItems.get(0).get("id");
        CodeCliTestSupport.Result idGet = execute(dataDir,
                "symbol", "get", "--index-id", indexId, "--id", symbolId);
        assertEquals(0, idGet.exit(), idGet.stderr());
        assertEquals(expectedLine(codeIndexService.getSymbolById(indexId, symbolId)), idGet.stdout());

        CodeCliTestSupport.Result qnGet = execute(dataDir,
                "symbol", "get", "--index-id", indexId, "--qualified-name", helloAdd);
        assertEquals(0, qnGet.exit(), qnGet.stderr());
        assertEquals(expectedLine(codeIndexService.findSymbolByQualifiedName(indexId, helloAdd)),
                qnGet.stdout());

        CodeCliTestSupport.Result missingGet = execute(dataDir,
                "symbol", "get", "--index-id", indexId, "--qualified-name", "com.example.NoSuch");
        assertEquals(0, missingGet.exit(), missingGet.stderr());
        assertEquals("null\n", missingGet.stdout());

        // ===== outline: stored file path is passed through unchanged =====
        String storedFile = codeIndexService.getFiles(indexId).get(0).getFilePath();
        CodeCliTestSupport.Result outline = execute(dataDir,
                "symbol", "outline", "--index-id", indexId, "--file", storedFile);
        assertEquals(0, outline.exit(), outline.stderr());
        assertEquals(expectedLine(codeIndexService.getFileOutline(indexId, storedFile)), outline.stdout());

        CodeCliTestSupport.Result missingOutline = execute(dataDir,
                "symbol", "outline", "--index-id", indexId, "--file", "no/such/File.java");
        assertEquals(0, missingOutline.exit(), missingOutline.stderr());
        assertEquals("null\n", missingOutline.stdout());

        // ===== source: body and signature-only =====
        SymbolSourceDTO withBody = codeIndexService.showSymbolSource(indexId, helloAdd, true);
        assertNotNull(withBody, "the fixture symbol must have source");
        assertNotNull(withBody.getSourceCode(), "sourceCode must be present with the body");
        CodeCliTestSupport.Result source = execute(dataDir,
                "symbol", "source", "--index-id", indexId, "--qualified-name", helloAdd);
        assertEquals(0, source.exit(), source.stderr());
        assertEquals(expectedLine(withBody), source.stdout());

        SymbolSourceDTO noBody = codeIndexService.showSymbolSource(indexId, helloAdd, false);
        assertNull(noBody.getSourceCode(), "no-body must return a null sourceCode");
        CodeCliTestSupport.Result sourceNoBody = execute(dataDir,
                "symbol", "source", "--index-id", indexId, "--qualified-name", helloAdd, "--no-body");
        assertEquals(0, sourceNoBody.exit(), sourceNoBody.stderr());
        assertEquals(expectedLine(noBody), sourceNoBody.stdout());

        // ===== refs: list payload sorted by (filePath, line, column, kind) =====
        List<ReferenceDTO> directRefs = codeIndexService.findReferencedBy(indexId, helloAdd, null, 50);
        CodeCliTestSupport.Result refs = execute(dataDir,
                "symbol", "refs", "--index-id", indexId, "--qualified-name", helloAdd);
        assertEquals(0, refs.exit(), refs.stderr());
        assertEquals(sortedRefs(JsonTool.parse(JsonTool.stringify(directRefs))),
                sortedRefs(JsonTool.parse(refs.stdout())));
    }

    @Test
    void symbolErrorPathsThroughArgv() throws IOException {
        String indexId = "sym-err";
        Path dataDir = index(CodeCliTestSupport.createJavaProject(tempDir.resolve("project")), indexId);
        List<List<String>> commands = List.of(
                List.of("find"),
                List.of("get", "--id", "s1"),
                List.of("outline", "--file", "A.java"),
                List.of("source", "--qualified-name", "com.example.Hello.add"),
                List.of("refs", "--qualified-name", "com.example.Hello.add"));

        for (List<String> command : commands) {
            List<String> base = new ArrayList<>(List.of("symbol"));
            base.addAll(command);

            List<String> missingIndexId = new ArrayList<>(base);
            CodeCliTestSupport.Result missing = execute(dataDir, missingIndexId.toArray(new String[0]));
            assertEquals(2, missing.exit(), missing.stderr());
            assertEquals("", missing.stdout());

            List<String> invalidIndexId = new ArrayList<>(base);
            invalidIndexId.addAll(List.of("--index-id", "bad.id"));
            CodeCliTestSupport.Result invalid = execute(dataDir, invalidIndexId.toArray(new String[0]));
            assertEquals(2, invalid.exit(), invalid.stderr());
            assertEquals("", invalid.stdout());
            assertTrue(invalid.stderr().contains("nop.err.code.cli.invalid-index-id"), invalid.stderr());

            List<String> unknownIndex = new ArrayList<>(base);
            unknownIndex.addAll(List.of("--index-id", "no-such-index"));
            CodeCliTestSupport.Result unknown = execute(dataDir, unknownIndex.toArray(new String[0]));
            assertEquals(1, unknown.exit(), unknown.stderr());
            assertEquals("", unknown.stdout());
            assertTrue(unknown.stderr().contains("code=nop.err.code.index-not-found"), unknown.stderr());
        }
    }

    // ===== helpers =====

    private Path index(Path project, String indexId) {
        Path dataDir = tempDir.resolve("data");
        CodeCliTestSupport.Result indexed = execute(dataDir,
                "index", "--project", project.toString(), "--index-id", indexId);
        assertEquals(0, indexed.exit(), indexed.stderr());
        return dataDir;
    }

    private static String expectedLine(Object payload) {
        return (payload == null ? "null" : JsonTool.stringify(payload)) + "\n";
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> sortedById(Object items) {
        List<Map<String, Object>> list = new ArrayList<>((List<Map<String, Object>>) items);
        list.sort(Comparator.comparing(item -> String.valueOf(item.get("id"))));
        return list;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> sortedRefs(Object refs) {
        List<Map<String, Object>> list = new ArrayList<>((List<Map<String, Object>>) refs);
        list.sort(Comparator
                .comparing((Map<String, Object> item) -> String.valueOf(item.get("filePath")))
                .thenComparingInt(item -> ((Number) item.get("line")).intValue())
                .thenComparingInt(item -> ((Number) item.get("column")).intValue())
                .thenComparing(item -> String.valueOf(item.get("kind"))));
        return list;
    }
}
