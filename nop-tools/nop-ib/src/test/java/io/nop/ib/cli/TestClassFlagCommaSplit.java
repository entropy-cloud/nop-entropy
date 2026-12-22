package io.nop.ib.cli;
  
import io.nop.ib.model.IbModel;
import io.nop.ib.NopIbMain;
import io.nop.ib.engine.IbEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * IB-FIX-9 (2026-12-06) pin: {@code ib-run test -pl :mod --class A,B,C} used to
 * hand the CLI's {@code --class} parser the ONE token {@code A,B,C}, which the
 * resolver then failed on: "cannot resolve module for test class: A,B,C" — the
 * comma list never reached per-class resolution. The parser now splits on
 * commas (parity with {@code --paths}), so each simple-name resolves on its own.
 */
class TestClassFlagCommaSplit {

    private Path repo;
    private IbEngine engine;
    private String prevCompileFnState;

    @BeforeEach
    void setup() throws Exception {
        repo = Files.createTempDirectory("ib-classflag");
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Map<String, Object> model = new java.util.LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", new java.util.LinkedHashMap<>());
        Map<String, Object> mod = new java.util.LinkedHashMap<>();
        mod.put("groupId", "g");
        mod.put("artifactId", "fixture");
        mod.put("version", "1");
        mod.put("packaging", "jar");
        mod.put("basedir", "fixture");
        mod.put("dependencies", List.of());
        mod.put("compilerExecutions", List.of());
        mod.put("execExecutionIds", List.of());
        mod.put("surefire", new java.util.LinkedHashMap<>());
        mod.put("externalArtifacts", List.of());
        mod.put("resources", List.of());
        mod.put("testResources", List.of());
        model.put("modules", List.of(mod));
        Files.writeString(repo.resolve(".nop-ib/model.json"),
                io.nop.ib.json.JsonOut.write(model));
        engine = new IbEngine(repo);
        io.nop.ib.index.UnitIndex index = io.nop.ib.index.UnitIndex.empty("fixture");
        io.nop.ib.index.ClassInfo info = new io.nop.ib.index.ClassInfo();
        info.setClassName("g.FixTest");
        info.setContentHash("h1");
        info.setAbiDigest("abi1");
        info.setSourceFile("src/test/java/g/FixTest.java");
        index.put(info);
        engine.getUnitStore().save(index);
    }

    private String[] err;

    private int run(String... classArgs) {
        String[] args = new String[classArgs.length + 1];
        args[0] = "test";
        System.arraycopy(classArgs, 0, args, 1, classArgs.length);
        java.io.ByteArrayOutputStream errBuf = new java.io.ByteArrayOutputStream();
        int code = NopIbMain.run(args, engine, repo,
                new java.io.PrintStream(new java.io.ByteArrayOutputStream(), true),
                new java.io.PrintStream(errBuf, true));
        err = new String[]{errBuf.toString()};
        return code;
    }

    @Test
    void commaSeparatedClassListResolvesEachNameIndependently() {
        int code = run("--class", "g.FixTest,MissingClass");
        assertEquals(Commands.EXIT_USAGE, code);
        // IB-FIX-9: the failure names ONLY the genuinely unresolvable class; the
        // resolvable one in the same comma list must not be dragged into the
        // error as one fused token ("FixTest,MissingClass" — the old bug).
        assertTrue(err[0].contains("cannot resolve module for test class: MissingClass"),
                "unresolvable class named on its own: " + err[0]);
        assertFalse(err[0].contains("g.FixTest,MissingClass"),
                "the comma list must not be treated as one class name: " + err[0]);
        assertFalse(err[0].contains("g.FixTest"), err[0]);
    }
}
