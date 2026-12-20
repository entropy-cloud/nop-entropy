package io.nop.ib.compile;

import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/*
 * Audit F-part2-01/02/03 regressions: a double-star glob must match zero
 * directory levels (top-level Cobol.g4 under the default include); empty
 * selection with non-empty inputs must fail-closed (never a fake-green ok
 * that saves a fingerprint); the ANTLR Tool child must time out via waitFor
 * (output pumped) and be tree-killed.
 */
class TestCodegenRegenerator {

    @AfterEach
    void restore() {
        System.clearProperty("nop.ib.codegen.java");
    }

    private static CodegenFreshness.ExecConf exec(List<String> includes) {
        return new CodegenFreshness.ExecConf(includes, List.of(), null, "target/generated-sources/antlr4",
                true, false);
    }

    // ------------------------------------------------------------------
    // F-part2-01: glob translation
    // ------------------------------------------------------------------

    @Test
    void doubleStarSlashMatchesTopLevelAndNested() {
        assertTrue(CodegenRegenerator.matches("**/*.g4", "Cobol.g4"));
        assertTrue(CodegenRegenerator.matches("**/*.g4", "lexer/CobolLexer.g4"));
        assertTrue(CodegenRegenerator.matches("**/*.g4", "a/b/C.g4"));
        assertFalse(CodegenRegenerator.matches("**/*.g4", "Cobol.g4x"));
        assertFalse(CodegenRegenerator.matches("**/*.g4", "x.txt"));
    }

    @Test
    void selectionIncludesTopLevelBeforeLaterPattern() {
        Path src = Path.of("src/main/antlr4");
        List<Path> inputs = List.of(
                src.resolve("Cobol.g4"),
                src.resolve("lexer/CobolLexer.g4"),
                src.resolve("parser/CobolParser.g4"));
        // first include matches only the lexer; the root grammar must still be
        // picked up by the later pattern (seen is recorded after the match)
        List<String> selected = CodegenRegenerator.selectGrammars(
                exec(List.of("**/lexer/*.g4", "**/*.g4")), src, inputs);
        assertEquals(List.of("lexer/CobolLexer.g4", "Cobol.g4", "parser/CobolParser.g4"), selected);
    }

    @Test
    void selectionExcludesFilterAfterMatch() {
        Path src = Path.of("src/main/antlr4");
        List<Path> inputs = List.of(src.resolve("Cobol.g4"), src.resolve("Ignore.g4"));
        CodegenFreshness.ExecConf conf = new CodegenFreshness.ExecConf(
                List.of("**/*.g4"), List.of("Ignore.g4"), null,
                "target/generated-sources/antlr4", true, false);
        assertEquals(List.of("Cobol.g4"),
                CodegenRegenerator.selectGrammars(conf, src, inputs));
    }

    // ------------------------------------------------------------------
    // F-part2-01: fail-closed on empty selection
    // ------------------------------------------------------------------

    @Test
    void emptySelectionWithInputsFailsClosed(@TempDir Path repo) throws Exception {
        IbModule mod = new IbModule();
        mod.setGroupId("g");
        mod.setArtifactId("mod-a");
        mod.setVersion("1.0");
        mod.setPackaging("jar");
        mod.setBasedir("mod-a");
        Path grammar = repo.resolve("mod-a/src/main/antlr4");
        Files.createDirectories(grammar);
        Files.writeString(grammar.resolve("Cobol.g4"), "grammar Cobol;\nstart: 'x' ;\n");
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.addModule(mod);

        Path fakeJar = repo.resolve("antlr4-4.13.2.jar");
        Files.writeString(fakeJar, "not-a-jar");
        CodegenFreshness.Spec spec = new CodegenFreshness.Spec(
                grammar, List.of(grammar.resolve("Cobol.g4")), "sig",
                List.of(exec(List.of("**/*.java"))), "4.13.2");

        CodegenRegenerator.Result r = CodegenRegenerator.regenerate(
                mod, model, spec, "4.13.2", v -> fakeJar, 60_000L);
        assertFalse(r.ok());
        assertFalse(r.fallback());
        assertTrue(r.detail().contains("matched none"));
    }

    // ------------------------------------------------------------------
    // F-part2-02: real waitFor-driven timeout + tree kill
    // ------------------------------------------------------------------

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    void hungToolTimesOutAndIsKilled(@TempDir Path repo) throws Exception {
        IbModule mod = new IbModule();
        mod.setGroupId("g");
        mod.setArtifactId("mod-a");
        mod.setVersion("1.0");
        mod.setPackaging("jar");
        mod.setBasedir("mod-a");
        Path grammar = repo.resolve("mod-a/src/main/antlr4");
        Files.createDirectories(grammar);
        Files.writeString(grammar.resolve("Cobol.g4"), "grammar Cobol;\nstart: 'x' ;\n");
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.addModule(mod);

        Path bin = repo.resolve("bin");
        Files.createDirectories(bin);
        Path fakeJava = bin.resolve("fakejava.sh");
        Files.writeString(fakeJava, "#!/bin/sh\necho $$ > " + bin.resolve("tool.pid") + "\nexec sleep 60\n");
        Files.setPosixFilePermissions(fakeJava,
                java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
        System.setProperty("nop.ib.codegen.java", fakeJava.toString());

        Path fakeJar = repo.resolve("antlr4-4.13.2.jar");
        Files.writeString(fakeJar, "not-a-jar");
        CodegenFreshness.Spec spec = new CodegenFreshness.Spec(
                grammar, List.of(grammar.resolve("Cobol.g4")), "sig",
                List.of(exec(List.of("**/*.g4"))), "4.13.2");

        long t0 = System.nanoTime();
        CodegenRegenerator.Result r = CodegenRegenerator.regenerate(
                mod, model, spec, "4.13.2", v -> fakeJar, 500L);
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;

        assertFalse(r.ok());
        assertTrue(r.detail().contains("timed out after 500ms"));
        assertTrue(elapsedMs < 20_000, "timeout must be waitFor-driven, took " + elapsedMs + "ms");

        // the hung child (and its sleep descendant) must not survive the kill;
        // SIGKILL delivery is asynchronous, so wait boundedly before asserting
        Path pidFile = bin.resolve("tool.pid");
        assertTrue(Files.exists(pidFile));
        long pid = Long.parseLong(Files.readString(pidFile).trim());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        ProcessHandle ph = ProcessHandle.of(pid).orElse(null);
        while (ph != null && ph.isAlive() && System.nanoTime() < deadline) {
            Thread.sleep(50);
            ph = ProcessHandle.of(pid).orElse(null);
        }
        if (ph != null)
            assertFalse(ph.isAlive());
    }
}
