package io.nop.code.cli;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;
import io.nop.autotest.junit.JunitAutoTestCase;
import io.nop.code.api.dto.ExportOptions;
import io.nop.code.api.dto.ExportResultDTO;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.code.service.api.ICodeIndexService;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.code.service.graph.ICodeIndexExporter;
import io.nop.core.lang.json.JsonTool;
import io.nop.dao.api.IDaoProvider;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Container E2E for the {@code resource-deps} command: real services, a temporary H2 database and
 * the CLI-owned XDSL fixture. The command layer is invoked through the real root command.
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestResourceDepsCommandContainer extends JunitAutoTestCase {
    private static final String INDEX_ID = "resdep-cli-e2e";

    /**
     * Ratchet: pinned after the first green run; the rebuild is a whole-graph replacement.
     * Three rows are fixture-internal; the other three are the deterministic x:schema dependency
     * that XDSL loading records for each loaded model.
     */
    private static final int EXPECTED_EDGE_ROWS = 6;

    /** Platform schema resolved by x:schema; not a foreign project path. */
    private static final String SCHEMA_PATH = "/nop/schema/xmeta.xdef";

    private static final String[] FIXTURE_FILES = {
            "base.xmeta", "child.xmeta", "broken.xmeta", "_delta/L001/child.xmeta"
    };

    @Inject
    IDaoProvider daoProvider;

    @Inject
    ICodeIndexService codeIndexService;

    @Inject
    IResourceDependencyIndexService resourceDependencyIndexService;

    @Inject
    ICodeIndexExporter exporter;

    @TempDir
    Path tempDir;

    @Override
    public File getCasesDir() {
        return new File(getTargetDir(), "_cases");
    }

    @Test
    void rebuildPersistsExactEdgesAndIsIdempotent() throws IOException {
        Path project = copyFixture(tempDir.resolve("project"), FIXTURE_FILES);
        String rootPrefix = fileVfsPath(project);

        CodeCliTestSupport.Result indexed = run("index", "--project", project.toString(),
                "--index-id", INDEX_ID);
        assertEquals(0, indexed.exit(), indexed.stderr());

        CodeCliTestSupport.Result result = run("resource-deps", "--index-id", INDEX_ID);
        assertEquals(0, result.exit(), result.stderr());
        Map<String, Object> payload = CodeCliTestSupport.parse(result.stdout());
        assertEquals("resource-deps", payload.get("command"));
        assertEquals(INDEX_ID, payload.get("indexId"));
        assertEquals(rootPrefix, payload.get("rootPath"));
        assertTrue(((Number) payload.get("edgeCount")).intValue() > 0);
        assertNotNull(payload.get("graphFingerprint"));

        List<NopResourceDependency> rows = edges(INDEX_ID);
        assertEquals(EXPECTED_EDGE_ROWS, rows.size(), "rows: " + signatures(rows));

        NopResourceDependency childBase = find(rows, "/child.xmeta", "/base.xmeta", "LOADER_REF");
        assertNotNull(childBase, "child → base LOADER_REF: " + signatures(rows));
        assertTrue(childBase.getResolved());
        assertEquals("base", childBase.getDeltaLayer());

        NopResourceDependency delta = find(rows, "/_delta/L001/child.xmeta", "/child.xmeta",
                "DELTA_OVERRIDE");
        assertNotNull(delta, "delta → child DELTA_OVERRIDE: " + signatures(rows));
        assertTrue(delta.getResolved());
        assertEquals("L001", delta.getDeltaLayer());

        NopResourceDependency broken = find(rows, "/broken.xmeta", "/broken.xmeta", "LOADER_REF");
        assertNotNull(broken, "broken self-edge: " + signatures(rows));
        assertFalse(broken.getResolved());
        assertEquals("load-failure", broken.getExtractorId());

        for (NopResourceDependency edge : rows) {
            assertTrue(edge.getFromPath().startsWith(rootPrefix), edge.getFromPath());
            if (Boolean.TRUE.equals(edge.getResolved())) {
                assertTrue(edge.getToPath().startsWith(rootPrefix)
                                || SCHEMA_PATH.equals(edge.getToPath()),
                        edge.getToPath());
            }
        }

        List<String> firstRun = signatures(rows);
        CodeCliTestSupport.Result repeated = run("resource-deps", "--index-id", INDEX_ID);
        assertEquals(0, repeated.exit(), repeated.stderr());
        List<NopResourceDependency> rowsAgain = edges(INDEX_ID);
        assertEquals(rows.size(), rowsAgain.size(), "repeat run must replace, not append");
        assertEquals(firstRun, signatures(rowsAgain));

        ExportOptions options = new ExportOptions();
        options.setCollections(List.of("resourceDependencies"));
        ExportResultDTO export = exporter.exportIndex(INDEX_ID, options);
        Map<String, Object> document = CodeCliTestSupport.parse(export.getSingleJson());
        List<Map<String, Object>> exported = resourceDependencies(document);
        assertEquals(rows.size(), exported.size(), "export face must expose the same edge set");
        assertTrue(exported.stream().anyMatch(row ->
                        String.valueOf(row.get("fromPath")).endsWith("/child.xmeta")
                                && String.valueOf(row.get("toPath")).endsWith("/base.xmeta")
                                && "LOADER_REF".equals(row.get("edgeType"))),
                "exported rows: " + exported);
    }

    @Test
    void emptyRootIsRejectedThenForced() throws IOException {
        Path root = Files.createDirectories(tempDir.resolve("empty-root"));
        assertGuard("resdep-guard-empty", root);
    }

    @Test
    void javaOnlyRootIsRejectedThenForced() throws IOException {
        Path root = tempDir.resolve("java-only-root");
        Path src = root.resolve("src/main/java/demo");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Hello.java"),
                "package demo;\n\npublic class Hello {\n}\n");
        assertGuard("resdep-guard-java", root);
    }

    @Test
    void allLoadFailuresAreRejectedThenForced() throws IOException {
        Path root = copyFixture(tempDir.resolve("broken-root"), "broken.xmeta");
        assertGuard("resdep-guard-broken", root);
    }

    // ===== helpers =====

    /**
     * Pins the post-call guard: the index root is the target directory (created through the
     * {@code index} command, the only CLI entry that writes {@code rootPath}), while an existing
     * graph and fingerprint are seeded directly through the real service.
     */
    private void assertGuard(String guardId, Path root) throws IOException {
        Path fixture = copyFixture(tempDir.resolve("seed-" + guardId), FIXTURE_FILES);

        CodeCliTestSupport.Result indexed = run("index", "--project", root.toString(),
                "--index-id", guardId);
        assertEquals(0, indexed.exit(), indexed.stderr());

        int seeded = resourceDependencyIndexService.indexResourceDependencies(guardId,
                fixture.toString());
        assertTrue(seeded > 0, "seed must create a graph");
        assertNotNull(codeIndexService.getGraphFingerprint(guardId), "seed must write a fingerprint");

        CodeCliTestSupport.Result rejected = run("resource-deps", "--index-id", guardId);
        assertEquals(1, rejected.exit(), rejected.stderr());
        assertEquals("", rejected.stdout());
        assertTrue(rejected.stderr().contains("nop-code: warning:"), rejected.stderr());
        assertTrue(rejected.stderr().contains("nop.err.code.cli.empty-resource-graph"),
                rejected.stderr());

        CodeCliTestSupport.Result forced = run("resource-deps", "--index-id", guardId, "--force");
        assertEquals(0, forced.exit(), forced.stderr());
        Map<String, Object> payload = CodeCliTestSupport.parse(forced.stdout());
        assertEquals(guardId, payload.get("indexId"));
        assertNull(payload.get("graphFingerprint"));
        assertTrue(forced.stderr().contains("nop-code: warning:"), forced.stderr());
    }

    private CodeCliTestSupport.Result run(String... argv) {
        return CodeCliTestSupport.execute(tempDir.resolve("data"), argv);
    }

    private List<NopResourceDependency> edges(String indexId) {
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        return daoProvider.daoFor(NopResourceDependency.class).findAllByQuery(query);
    }

    private static NopResourceDependency find(List<NopResourceDependency> rows, String fromSuffix,
                                             String toSuffix, String edgeType) {
        for (NopResourceDependency row : rows) {
            if (row.getFromPath().endsWith(fromSuffix)
                    && row.getToPath().endsWith(toSuffix)
                    && edgeType.equals(row.getEdgeType())) {
                return row;
            }
        }
        return null;
    }

    private static List<String> signatures(List<NopResourceDependency> rows) {
        List<String> out = new ArrayList<>();
        for (NopResourceDependency row : rows) {
            out.add(row.getFromPath() + "|" + row.getToPath() + "|" + row.getEdgeType() + "|"
                    + row.getDeltaLayer() + "|" + row.getResolved() + "|" + row.getExtractorId());
        }
        out.sort(String::compareTo);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> resourceDependencies(Map<String, Object> document) {
        Object value = document.get("resourceDependencies");
        assertNotNull(value, "export document: " + document.keySet());
        return (List<Map<String, Object>>) value;
    }

    private Path copyFixture(Path target, String... relativeFiles) throws IOException {
        for (String relative : relativeFiles) {
            Path out = target.resolve(relative);
            Files.createDirectories(out.getParent());
            try (InputStream in = getClass().getResourceAsStream("/resdep-models/" + relative)) {
                assertNotNull(in, relative);
                Files.copy(in, out);
            }
        }
        return target;
    }

    private static String fileVfsPath(Path path) throws IOException {
        return "file:" + path.toRealPath().toString().replace('\\', '/');
    }
}
