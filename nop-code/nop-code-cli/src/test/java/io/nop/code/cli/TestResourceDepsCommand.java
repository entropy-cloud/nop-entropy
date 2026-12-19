package io.nop.code.cli;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.store.DefaultVirtualFileSystem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code resource-deps} command behaviour through the real root command (argv level), with fake
 * services injected into the subcommand instance. No container is started.
 */
class TestResourceDepsCommand {
    @TempDir
    Path tempDir;

    private final CliTestSupport support = new CliTestSupport();
    private final FakeCodeIndexService codeService = new FakeCodeIndexService();
    private final FakeResourceDependencyIndexService resdepService =
            new FakeResourceDependencyIndexService();

    private DefaultVirtualFileSystem vfs;
    private Path root;

    @BeforeEach
    void setUp() throws IOException {
        support.saveProperties();
        // Root validation resolves the stored path through the platform VFS (design §3.6).
        vfs = new DefaultVirtualFileSystem();
        VirtualFileSystem.registerInstance(vfs);
        root = Files.createDirectories(tempDir.resolve("project"));
        codeService.indexIds = new ArrayList<>(List.of("idx"));
        codeService.rootPath = fileVfsPath(root);
    }

    @AfterEach
    void tearDown() {
        VirtualFileSystem.unregisterInstance(vfs);
        support.restoreProperties();
    }

    // ===== usage and index checks =====

    @Test
    void missingIndexIdIsUsageError() {
        CliTestSupport.Result result = run("resource-deps");

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("--index-id"), result.stderr());
    }

    @Test
    void invalidIndexIdIsUsageError() {
        CliTestSupport.Result result = run("resource-deps", "--index-id", "bad id!");

        assertEquals(2, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("nop.err.code.cli.invalid-index-id"), result.stderr());
        assertEquals(0, resdepService.fullCalls.get());
    }

    @Test
    void unknownIndexFailsBeforeRebuild() {
        codeService.indexIds = new ArrayList<>();

        CliTestSupport.Result result = run("resource-deps", "--index-id", "missing");

        assertEquals(1, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("nop.err.code.index-not-found"), result.stderr());
        assertEquals(0, resdepService.fullCalls.get());
    }

    // ===== resource root validation =====

    @Test
    void missingRootIsRejected() {
        codeService.rootPath = null;

        CliTestSupport.Result result = run("resource-deps", "--index-id", "idx");

        assertEquals(1, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("nop.err.code.cli.index-root-invalid"), result.stderr());
        assertEquals(0, resdepService.fullCalls.get());
    }

    @Test
    void filesystemRootSentinelIsRejected() {
        codeService.rootPath = "/";

        CliTestSupport.Result result = run("resource-deps", "--index-id", "idx");

        assertEquals(1, result.exitCode(), result.stderr());
        assertTrue(result.stderr().contains("nop.err.code.cli.index-root-invalid"), result.stderr());
        assertEquals(0, resdepService.fullCalls.get());
    }

    @Test
    void nonexistentRootIsRejected() {
        codeService.rootPath = fileVfsPath(tempDir.resolve("no-such-dir"));

        CliTestSupport.Result result = run("resource-deps", "--index-id", "idx");

        assertEquals(1, result.exitCode(), result.stderr());
        assertTrue(result.stderr().contains("nop.err.code.cli.index-root-invalid"), result.stderr());
        assertEquals(0, resdepService.fullCalls.get());
    }

    @Test
    void fileRootIsRejected() throws IOException {
        Path file = Files.writeString(tempDir.resolve("a-file"), "x");
        codeService.rootPath = fileVfsPath(file);

        CliTestSupport.Result result = run("resource-deps", "--index-id", "idx");

        assertEquals(1, result.exitCode(), result.stderr());
        assertTrue(result.stderr().contains("nop.err.code.cli.index-root-invalid"), result.stderr());
        assertEquals(0, resdepService.fullCalls.get());
    }

    @Test
    void unreadableRootIsRejected() throws IOException {
        Assumptions.assumeTrue(root.getFileSystem().supportedFileAttributeViews().contains("posix"),
                "POSIX permissions required");
        Set<PosixFilePermission> original = Files.getPosixFilePermissions(root);
        Files.setPosixFilePermissions(root, EnumSet.noneOf(PosixFilePermission.class));
        try {
            CliTestSupport.Result result = run("resource-deps", "--index-id", "idx");

            assertEquals(1, result.exitCode(), result.stderr());
            assertTrue(result.stderr().contains("nop.err.code.cli.index-root-invalid"), result.stderr());
            assertEquals(0, resdepService.fullCalls.get());
        } finally {
            Files.setPosixFilePermissions(root, original);
        }
    }

    // ===== service failures =====

    @Test
    void missingServiceBeanFails() {
        CliTestSupport.Result result = runWithoutResourceService("resource-deps", "--index-id", "idx");

        assertEquals(1, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertFalse(result.stderr().contains("may have been cleared"),
                "bean resolution happens before the rebuild: " + result.stderr());
    }

    @Test
    void serviceFailureAfterDeleteWarnsAboutDataLoss() {
        resdepService.failure = new NopException(io.nop.code.service.NopCodeErrors.ERR_CODE_INVALID_PATH);

        CliTestSupport.Result result = run("resource-deps", "--index-id", "idx");

        assertEquals(1, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("nop-code: warning:"), result.stderr());
        assertTrue(result.stderr().contains("may have been cleared or left incomplete"),
                result.stderr());
        assertTrue(result.stderr().contains("nop-code: error:"), result.stderr());
        assertEquals(1, resdepService.fullCalls.get());
    }

    @Test
    void runtimeFailureAfterDeleteAlsoWarns() {
        resdepService.failure = new IllegalStateException("boom");

        CliTestSupport.Result result = run("resource-deps", "--index-id", "idx");

        assertEquals(1, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("may have been cleared or left incomplete"),
                result.stderr());
    }

    // ===== zero-edge guard =====

    @Test
    void zeroEdgesWithoutForceFails() {
        resdepService.edgeCount = 0;
        codeService.graphFingerprint = "fp";

        CliTestSupport.Result result = run("resource-deps", "--index-id", "idx");

        assertEquals(1, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("nop.err.code.cli.empty-resource-graph"),
                result.stderr());
        assertTrue(result.stderr().contains("nop-code: warning:"), result.stderr());
    }

    @Test
    void zeroEdgesWithForceSucceedsWithWarning() {
        resdepService.edgeCount = 0;
        codeService.graphFingerprint = "fp";

        CliTestSupport.Result result = run("resource-deps", "--index-id", "idx", "--force");

        assertEquals(0, result.exitCode(), result.stderr());
        Map<String, Object> payload = parse(result.stdout());
        assertEquals(0, ((Number) payload.get("edgeCount")).intValue());
        assertEquals("fp", payload.get("graphFingerprint"));
        assertTrue(result.stderr().contains("nop-code: warning:"), result.stderr());
    }

    @Test
    void unresolvedOnlyGraphWithoutForceFails() {
        // All-load-failure shape: edges exist but the resolved fingerprint is null.
        resdepService.edgeCount = 3;
        codeService.graphFingerprint = null;

        CliTestSupport.Result result = run("resource-deps", "--index-id", "idx");

        assertEquals(1, result.exitCode(), result.stderr());
        assertEquals("", result.stdout());
        assertTrue(result.stderr().contains("nop.err.code.cli.empty-resource-graph"),
                result.stderr());
    }

    @Test
    void unresolvedOnlyGraphWithForceSucceeds() {
        resdepService.edgeCount = 3;
        codeService.graphFingerprint = null;

        CliTestSupport.Result result = run("resource-deps", "--index-id", "idx", "--force");

        assertEquals(0, result.exitCode(), result.stderr());
        Map<String, Object> payload = parse(result.stdout());
        assertEquals(3, ((Number) payload.get("edgeCount")).intValue());
        assertNull(payload.get("graphFingerprint"));
        assertTrue(result.stderr().contains("nop-code: warning:"), result.stderr());
    }

    // ===== success =====

    @Test
    void successWritesSinglePayload() {
        resdepService.edgeCount = 5;
        codeService.graphFingerprint = "abc123";

        CliTestSupport.Result result = run("resource-deps", "--index-id", "idx");

        assertEquals(0, result.exitCode(), result.stderr());
        Map<String, Object> payload = parse(result.stdout());
        assertEquals("resource-deps", payload.get("command"));
        assertEquals("idx", payload.get("indexId"));
        assertEquals(codeService.rootPath, payload.get("rootPath"));
        assertEquals(5, ((Number) payload.get("edgeCount")).intValue());
        assertEquals("abc123", payload.get("graphFingerprint"));
        assertEquals("", result.stderr());
        assertEquals(1, result.stdout().lines().count(), result.stdout());
        assertTrue(result.stdout().endsWith("\n"));
        assertEquals("idx", resdepService.lastIndexId);
        assertEquals(codeService.rootPath, resdepService.lastVfsPath);
    }

    // ===== helpers =====

    private static String fileVfsPath(Path path) {
        return "file:" + path.toAbsolutePath().toString().replace('\\', '/');
    }

    private CliTestSupport.Result run(String... argv) {
        return run(true, argv);
    }

    private CliTestSupport.Result runWithoutResourceService(String... argv) {
        return run(false, argv);
    }

    private CliTestSupport.Result run(boolean injectResourceService, String... argv) {
        List<String> args = new ArrayList<>();
        args.add("--data-dir");
        args.add(tempDir.resolve("data").toString());
        args.addAll(Arrays.asList(argv));
        return CliTestSupport.run(() -> newCommandLine(injectResourceService),
                (a, task) -> task.getAsInt(), args.toArray(new String[0]));
    }

    private CommandLine newCommandLine(boolean injectResourceService) {
        CommandLine commandLine = new CommandLine(new NopCodeRootCommand());
        ResourceDepsCommand command = (ResourceDepsCommand) commandLine
                .getSubcommands().get("resource-deps").getCommand();
        command.setCodeIndexService(codeService);
        if (injectResourceService) {
            command.setResourceDependencyIndexService(resdepService);
        }
        return commandLine;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String json) {
        return (Map<String, Object>) JsonTool.parse(json);
    }
}
