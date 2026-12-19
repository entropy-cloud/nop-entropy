package io.nop.code.cli;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.autotest.junit.JunitAutoTestCase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static io.nop.code.cli.CodeCliTestSupport.execute;
import static io.nop.code.cli.CodeCliTestSupport.parse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Container test for the {@code index} command: real {@code ICodeIndexService} bean on a temporary
 * H2 database, driven through the root {@link NopCodeRootCommand} at argv level.
 *
 * <p>Snapshot mode stays at the default CHECKING; the snapshot directory is redirected to
 * {@code target/_cases} so the module root never gets a {@code _cases/} directory.
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.FALSE)
public class TestIndexCommandContainer extends JunitAutoTestCase {
    @TempDir
    Path tempDir;

    @Override
    public File getCasesDir() {
        return new File(getTargetDir(), "_cases");
    }

    @Test
    void indexLifecycleThroughArgv() throws IOException {
        Path project = CodeCliTestSupport.createJavaProject(tempDir.resolve("project"));
        Path dataDir = tempDir.resolve("data");

        CodeCliTestSupport.Result created = execute(dataDir,
                "index", "--project", project.toString(), "--index-id", "it-life");
        assertEquals(0, created.exit(), created.stderr());
        Map<String, Object> payload = parse(created.stdout());
        assertEquals("index", payload.get("command"));
        assertEquals("it-life", payload.get("indexId"));
        assertEquals(project.toRealPath().toString(), payload.get("projectPath"));
        int fileCount = ((Number) payload.get("fileCount")).intValue();
        assertTrue(fileCount > 0, created.stdout());
        assertEquals("materialized", payload.get("metrics"));
        assertEquals(1, created.stdout().lines().count(), created.stdout());
        assertTrue(created.stdout().endsWith("\n"));

        CodeCliTestSupport.Result list = execute(dataDir, "index", "--list");
        assertEquals(0, list.exit(), list.stderr());
        assertTrue(indexIds(list).contains("it-life"), list.stdout());

        CodeCliTestSupport.Result stats = execute(dataDir, "index", "--stats", "--index-id", "it-life");
        assertEquals(0, stats.exit(), stats.stderr());
        Map<String, Object> statsPayload = parse(stats.stdout());
        assertEquals("it-life", statsPayload.get("indexId"));
        assertEquals(fileCount, ((Number) statsPayload.get("fileCount")).intValue());
        assertTrue(((Number) statsPayload.get("symbolCount")).intValue() > 0, stats.stdout());

        CodeCliTestSupport.Result deleted = execute(dataDir, "index", "--delete", "--index-id", "it-life");
        assertEquals(0, deleted.exit(), deleted.stderr());
        assertEquals(Boolean.TRUE, parse(deleted.stdout()).get("deleted"));

        CodeCliTestSupport.Result listAfter = execute(dataDir, "index", "--list");
        assertFalse(indexIds(listAfter).contains("it-life"), listAfter.stdout());

        CodeCliTestSupport.Result statsAfter = execute(dataDir, "index", "--stats", "--index-id", "it-life");
        assertEquals(1, statsAfter.exit());
        assertEquals("", statsAfter.stdout());
        assertTrue(statsAfter.stderr().contains("code=nop.err.code.index-not-found"), statsAfter.stderr());
    }

    @Test
    void moduleRootHasNoCasesDir() {
        File moduleRoot = new File(getTargetDir(), "..");
        assertFalse(new File(moduleRoot, "_cases").exists(),
                "snapshot cases must stay under target/_cases");
    }

    @SuppressWarnings("unchecked")
    private static List<String> indexIds(CodeCliTestSupport.Result result) {
        return (List<String>) parse(result.stdout()).get("indexIds");
    }
}
