package io.nop.cli.commands;

import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.lint.core.engine.LanguageRegistry;
import io.nop.lint.core.engine.LintProfile;
import io.nop.refactor.core.cli.NopRefactorCli;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rename subcommand's ORM end-to-end matrix (plan 2658/WI-R2, Phase 2):
 * both SPI providers (java + orm) live on this module's test classpath, and
 * {@code --language orm} selects the {@code OrmSymbolResolverAdapter} — the
 * rename lands on the orm.xml column {@code name} attribute values and the
 * hand-maintained view.xml tokens, while the generated surfaces ({@code
 * _gen}, {@code _}-prefixed, {@code target/}) stay byte-identical. The
 * harness shape mirrors {@code TestCliRefactorRenameEndToEnd}: real
 * {@link NopRefactorCli#runFull} invocations, with re-read disk assertions
 * (Anti-Hollow: the CLI entry reaches the disk).
 */
public class TestCliRefactorRenameOrmEndToEnd {

    private static final String ORM = """
            <?xml version="1.0" encoding="UTF-8"?>
            <orm>
                <entity className="app.demo.dao.entity.ErpDemoEmployee" displayName="员工">
                    <column name="birthDate" displayName="出生日期" code="BIRTH_DATE" propId="7"/>
                    <column name="paymentDate" displayName="发放日期" code="PAYMENT_DATE" propId="8"/>
                </entity>
            </orm>
            """;

    private static final String VIEW = """
            <?xml version="1.0" encoding="UTF-8"?>
            <view>
                <grid>
                    <col id="paymentDate" width="120"/>
                </grid>
                <fields>
                    paymentDate[发放日期]
                </fields>
            </view>
            """;

    private static final String GEN_VIEW = """
            <?xml version="1.0" encoding="UTF-8"?>
            <view>
                <grid><col id="paymentDate"/></grid>
            </view>
            """;

    @TempDir
    Path tempDir;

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

    private record Fixture(Path orm, Path view, Path genView) {
    }

    private Fixture writeFixture(String dir) throws Exception {
        Path orm = tempDir.resolve(dir).resolve("app.demo.orm.xml");
        Files.createDirectories(orm.getParent());
        Files.writeString(orm, ORM, StandardCharsets.UTF_8);
        Path view = orm.getParent().resolve("ErpDemo.view.xml");
        Files.writeString(view, VIEW, StandardCharsets.UTF_8);
        Path genView = orm.getParent().resolve("_gen").resolve("_ErpDemo.view.xml");
        Files.createDirectories(genView.getParent());
        Files.writeString(genView, GEN_VIEW, StandardCharsets.UTF_8);
        return new Fixture(orm, view, genView);
    }

    private String fixtureArg(String dir) {
        return tempDir.resolve(dir).toString();
    }

    @Test
    public void ormPreviewShowsBothFacesAndWritesNothing() throws Exception {
        Fixture f = writeFixture("preview");
        Run run = run("rename", "preview", "--language", "orm", "--symbol",
                "app.demo.dao.entity.ErpDemoEmployee.paymentDate", "--new-name",
                "payDate", fixtureArg("preview"));

        assertEquals(0, run.exitCode(), run.stdout + run.stderr);
        assertTrue(run.stdout().contains("dry-run"), run.stdout());
        assertTrue(run.stdout().contains("-") && run.stdout().contains("+"),
                "the diff carries both faces: " + run.stdout());
        assertTrue(run.stdout().contains("payDate"), run.stdout());
        assertTrue(run.stdout().contains("symbolIntact=true"), run.stdout());
        assertEquals(ORM, Files.readString(f.orm()), "preview never touches the file");
        assertEquals(VIEW, Files.readString(f.view()), "preview never touches the file");
    }

    @Test
    public void ormApplyLandsOrmAndViewFacesGeneratedStayByteIdentical() throws Exception {
        Fixture f = writeFixture("apply");
        Run run = run("rename", "apply", "--language", "orm", "--symbol",
                "app.demo.dao.entity.ErpDemoEmployee.paymentDate", "--new-name",
                "payDate", fixtureArg("apply"));

        assertEquals(0, run.exitCode(), run.stdout + run.stderr);
        assertTrue(run.stdout().contains("(written)"), run.stdout());
        assertTrue(run.stdout().contains("symbolIntact=true"), run.stdout());

        String orm = Files.readString(f.orm());
        assertTrue(orm.contains("name=\"payDate\""), orm);
        assertFalse(orm.contains("paymentDate"), orm);
        assertTrue(orm.contains("code=\"PAYMENT_DATE\""),
                "the column code attribute is out of scope and untouched: " + orm);
        String view = Files.readString(f.view());
        assertTrue(view.contains("id=\"payDate\""), view);
        assertTrue(view.contains("payDate[发放日期]"), view);
        assertFalse(view.contains("paymentDate"), view);
        assertEquals(GEN_VIEW, Files.readString(f.genView()),
                "the generated surface is byte-invariant (skip evidence)");
    }

    @Test
    public void ormConflictExitsNonApplied() throws Exception {
        writeFixture("conflict");
        Run run = run("rename", "preview", "--language", "orm", "--symbol",
                "app.demo.dao.entity.ErpDemoEmployee.birthDate", "--new-name",
                "paymentDate", fixtureArg("conflict"));

        assertEquals(1, run.exitCode(), run.stdout + run.stderr);
        assertTrue(run.stdout().contains("[CONFLICT]"), run.stdout());
    }

    @Test
    public void ormUnknownLanguageAbortsAtFlagValidation() throws Exception {
        writeFixture("unknown");
        Run run = run("rename", "preview", "--language", "klingon", "--symbol",
                "app.demo.dao.entity.ErpDemoEmployee.paymentDate", "--new-name",
                "payDate", fixtureArg("unknown"));

        assertEquals(2, run.exitCode(), run.stdout + run.stderr);
        assertTrue(run.stderr().contains("unknown --language"), run.stderr());
    }

    @Test
    public void ormUnknownEntityIsAStructuredPartial() throws Exception {
        writeFixture("unresolved");
        Run run = run("rename", "preview", "--language", "orm", "--symbol",
                "app.demo.dao.entity.Missing.prop", "--new-name", "payDate",
                fixtureArg("unresolved"));

        assertEquals(1, run.exitCode(), run.stdout + run.stderr);
        assertTrue(run.stdout().contains("[UNRESOLVED_TARGET]"), run.stdout());
    }

    @Test
    public void defaultNoFlagFormStillRenamesJavaOnDualProviderClasspath()
            throws Exception {
        // plan 2658 adjudication 1's downward-compatibility guarantee: the
        // --language default 'java' keeps the R1 no-flag call form working
        // with both adapters on the classpath
        Path dir = tempDir.resolve("java-default");
        Path service = dir.resolve("a").resolve("Service.java");
        Files.createDirectories(service.getParent());
        Files.writeString(service, """
                package a;

                public class Service {
                    private int limit;
                }
                """, StandardCharsets.UTF_8);
        Run run = run("rename", "apply", "--symbol", "a.Service", "--new-name", "Svc",
                dir.toString());

        assertEquals(0, run.exitCode(), run.stdout + run.stderr);
        assertTrue(Files.readString(service).contains("class Svc"),
                "the default java adapter served the no-flag form");
    }
}
