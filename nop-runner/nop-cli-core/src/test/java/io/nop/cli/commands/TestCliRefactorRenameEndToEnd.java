package io.nop.cli.commands;

import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.lint.core.engine.LanguageRegistry;
import io.nop.lint.core.engine.LintProfile;
import io.nop.refactor.core.NopRefactorException;
import io.nop.refactor.core.cli.NopRefactorCli;
import io.nop.refactor.core.cli.RenameCliSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rename subcommand's end-to-end matrix (plan 2655/WI-R1, adjudication 7
 * as revised by approver-2: the e2e lives here in nop-cli-core — the
 * nop-refactor-java runtime dependency makes the adapter visible on this
 * module's test classpath, while nop-refactor-core cannot carry it without
 * closing a Maven reactor cycle). The harness shape mirrors
 * nop-refactor-core's {@code TestRefactorCliEndToEnd}: real
 * {@link NopRefactorCli#runFull} invocations over fixture java files under
 * {@code target/} (the path grammar constrains rewrites to the working
 * directory), with re-read disk assertions — preview writes nothing, apply
 * lands the rename across files, an unresolvable FQN is a structured
 * nonApplied partial (exit 1), both render faces carry the same payload, and
 * a classpath without any adapter provider aborts structurally.
 */
public class TestCliRefactorRenameEndToEnd {

    private static final String SERVICE_SOURCE = """
            package a;

            public class Service {
                private int limit;

                public int getLimit() {
                    return limit;
                }
            }
            """;

    private static final String CALLER_SOURCE = """
            package a;

            public class Caller {
                public int use(Service service) {
                    return service.getLimit();
                }
            }
            """;

    @BeforeAll
    static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    private record Run(int exitCode, String stdout, String stderr) {
    }

    private Run run(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = NopRefactorCli.runFull(args, LanguageRegistry.discoverDefaults(),
                LintProfile.STANDARD, new PrintStream(out), new PrintStream(err));
        return new Run(code, out.toString(StandardCharsets.UTF_8),
                err.toString(StandardCharsets.UTF_8));
    }

    private List<Path> writeFixture(String dir) throws Exception {
        Path service = Path.of("target", "cli-rename-e2e", dir, "a", "Service.java");
        Files.createDirectories(service.getParent());
        Files.writeString(service, SERVICE_SOURCE, StandardCharsets.UTF_8);
        Path caller = service.getParent().resolve("Caller.java");
        Files.writeString(caller, CALLER_SOURCE, StandardCharsets.UTF_8);
        return List.of(service, caller);
    }

    private Path fixtureDir(String dir) {
        return Path.of("target", "cli-rename-e2e", dir);
    }

    @Test
    public void previewResolvesRendersDiffAndSymbolIntactWritesNothing() throws Exception {
        List<Path> files = writeFixture("preview");
        Run run = run("rename", "preview", "--symbol", "a.Service", "--new-name", "Svc",
                fixtureDir("preview").toString());

        assertEquals(0, run.exitCode(), run.stdout + run.stderr);
        assertTrue(run.stdout().contains("dry-run"), run.stdout());
        assertTrue(run.stdout().contains("-") && run.stdout().contains("+"),
                "the unified diff is the console face: " + run.stdout());
        assertTrue(run.stdout().contains("symbolIntact=true"),
                "the rename RESOLVED face carries the intact assertion: " + run.stdout());
        assertEquals(SERVICE_SOURCE, Files.readString(files.get(0)),
                "preview never touches the file");
        assertEquals(CALLER_SOURCE, Files.readString(files.get(1)),
                "preview never touches the file");
    }

    @Test
    public void applyRenamesAcrossFilesAndExitsZero() throws Exception {
        writeFixture("apply");
        Run run = run("rename", "apply", "--symbol", "a.Service", "--new-name", "Svc",
                fixtureDir("apply").toString());

        assertEquals(0, run.exitCode(), run.stdout + run.stderr);
        assertTrue(run.stdout().contains("(written)"), run.stdout());
        assertTrue(run.stdout().contains("symbolIntact=true"), run.stdout());
        assertTrue(Files.readString(files0("apply")).contains("class Svc"),
                "the declaration file landed the rename");
        String landed = Files.readString(files1("apply"));
        assertTrue(landed.contains("Svc service"),
                "the bound reference in the second file landed the rename");
        assertFalse(landed.contains("Service"),
                "every bound occurrence in the second file renamed (re-read disk assertion)");
        assertFalse(Files.readString(files0("apply")).contains("class Service"),
                "the old declaration name is gone (re-read disk assertion)");
    }

    @Test
    public void unresolvedFqnIsAStructuredPartialWithExitOne() throws Exception {
        writeFixture("unresolved");
        Run run = run("rename", "preview", "--symbol", "a.Missing", "--new-name", "X",
                fixtureDir("unresolved").toString());

        assertEquals(1, run.exitCode(), run.stdout + run.stderr);
        assertTrue(run.stdout().contains("[UNRESOLVED_TARGET]"), run.stdout());
    }

    @Test
    public void jsonFaceCarriesTheSamePayload() throws Exception {
        writeFixture("json");
        Run console = run("rename", "preview", "--symbol", "a.Service", "--new-name", "Svc",
                fixtureDir("json").toString());
        Run json = run("rename", "preview", "--json", "--symbol", "a.Service",
                "--new-name", "Svc", fixtureDir("json").toString());

        assertEquals(console.exitCode(), json.exitCode());
        assertTrue(json.stdout().contains("\"applied\": false"), json.stdout());
        assertTrue(json.stdout().contains("\"diff\""), json.stdout());
        assertTrue(json.stdout().contains("\"symbolIntact\": true"), json.stdout());
        assertFalse(console.stdout().isEmpty());
    }

    @Test
    public void noProviderAbortsStructurally() {
        // the reverse wiring face: a classpath without any registered
        // SymbolResolverAdapter provider is a structured deployment error,
        // never a silent empty result (the runFull path maps it to exit 2);
        // the id-filtered selection faces the same empty provider set the
        // same way (plan 2658 adjudication 1's 0-match face)
        NopRefactorException e = assertThrows(NopRefactorException.class,
                () -> RenameCliSupport.resolveResolver(List.of()));
        assertTrue(e.getMessage().contains("nop-refactor-java"), e.getMessage());
        NopRefactorException idFiltered = assertThrows(NopRefactorException.class,
                () -> RenameCliSupport.resolveResolver(List.of(), "java"));
        assertTrue(idFiltered.getMessage().contains("nop-refactor-java"),
                idFiltered.getMessage());
    }

    @Test
    public void memberOffsetLocatorLandsMallShapeCjkRenameEndToEnd()
            throws Exception {
        // plan 2661/WI-F3 e2e: the member face via the --file/--offset
        // locator, mall-shaped (private method + multiple bare call sites),
        // CJK comments pinning the byte→char mapping, unequal-length
        // newName — the span-sort defect used to fail this face closed
        // before the declaringSpans sort landed.
        String source = """
                package a;

                // 短信通知服务（中文注释锁定多字节偏移面）
                public class MallNotificationService {
                    private void sendSms(String phone) {
                    }

                    public void onOrderPaid() {
                        sendSms("13800000000");
                    }

                    public void onRefundApproved() {
                        this.sendSms("13700000000");
                    }
                }
                """;
        Path service = Path.of("target", "cli-rename-e2e", "member-offset",
                "a", "MallNotificationService.java");
        Files.createDirectories(service.getParent());
        Files.writeString(service, source, StandardCharsets.UTF_8);
        long offset = source.substring(0,
                source.indexOf("void sendSms")).getBytes(StandardCharsets.UTF_8).length + 5;
        Path dir = Path.of("target", "cli-rename-e2e", "member-offset");

        Run run = run("rename", "apply", "--file", service.toString(),
                "--offset", Long.toString(offset), "--new-name", "dispatchSms",
                "--language", "java", dir.toString());

        assertEquals(0, run.exitCode(), run.stdout + run.stderr);
        assertTrue(run.stdout().contains("(written)"), run.stdout());
        assertTrue(run.stdout().contains("symbolIntact=true"), run.stdout());
        String landed = Files.readString(service, StandardCharsets.UTF_8);
        assertFalse(landed.contains("sendSms"),
                "declaration and every bare/this. call site renamed: " + landed);
        assertEquals(source.replace("sendSms", "dispatchSms"), landed,
                "the landed file is the exact per-occurrence rename, CJK intact");
    }

    private Path files0(String dir) {
        return fixtureDir(dir).resolve("a").resolve("Service.java");
    }

    private Path files1(String dir) {
        return fixtureDir(dir).resolve("a").resolve("Caller.java");
    }
}
