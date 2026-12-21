package io.nop.ib.compile;

import io.nop.ib.index.UnitIndexStore;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.scope.PlanResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2026-12-14 generator-input freshness gate (upstream root fix):
 *
 * <ul>
 *   <li>input closure extraction: grammars under the antlr4 source dir plus
 *       the plugin configuration signature (listener/visitor/libDirectory
 *       flips are inputs too);</li>
 *   <li>THREE-state judgement: no fingerprint → stale; grammar edit → stale;
 *       config flip → stale; unchanged inputs + matching fingerprint → fresh
 *       (the fast path compiles as before);</li>
 *   <li>executor wiring: a stale module delegates {@code generate-sources}
 *       exactly once, then the saved fingerprint keeps later runs on the fast
 *       path; a grammar-only change classifies GEN_OR_MODEL.</li>
 * </ul>
 */
class TestCodegenFreshness {

    private static final String POM = """
            <project>
              <build>
                <plugins>
                  <plugin>
                    <groupId>org.antlr</groupId>
                    <artifactId>antlr4-maven-plugin</artifactId>
                    <version>4.13.2</version>
                    <configuration>
                      <listener>true</listener>
                      <visitor>false</visitor>
                    </configuration>
                    <executions>
                      <execution>
                        <id>default</id>
                        <goals><goal>antlr4</goal></goals>
                        <configuration>
                          <libDirectory>${project.basedir}/src/main/antlr4/a</libDirectory>
                        </configuration>
                      </execution>
                    </executions>
                  </plugin>
                </plugins>
              </build>
            </project>
            """;

    private static final String GEN_JAVA = """
            package a;

            public class Gen {
                public int value() {
                    return 1;
                }
            }
            """;

    private static final String USE_JAVA = """
            package a;

            public class Use {
                public Gen gen() {
                    return new Gen();
                }
            }
            """;

    private IbModule module(@TempDir Path repo) throws Exception {
        IbModule mod = new IbModule();
        mod.setGroupId("g");
        mod.setArtifactId("mod-a");
        mod.setVersion("1.0");
        mod.setPackaging("jar");
        mod.setBasedir("mod-a");
        mod.setSourceDir("mod-a/src/main/java");
        mod.setOutputDir("mod-a/target/classes");
        // the generated parser/listener sources reference the antlr4 runtime;
        // give the fixture module a real runtime artifact from the local repo
        // (same artifact the maven plugin itself would place on the classpath)
        mod.setExternalArtifacts(List.of("org.antlr:antlr4-runtime:jar:4.13.2:compile"));
        return mod;
    }

    private IbModel model(@TempDir Path repo, IbModule mod, String pom) throws Exception {
        Path src = repo.resolve("mod-a/src/main/java/a");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Use.java"), USE_JAVA);
        Path gen = repo.resolve("mod-a/target/generated-sources/antlr4/a");
        Files.createDirectories(gen);
        Files.writeString(gen.resolve("Gen.java"), GEN_JAVA);
        Path grammar = repo.resolve("mod-a/src/main/antlr4/a");
        Files.createDirectories(grammar);
        Files.writeString(grammar.resolve("G.g4"), "grammar G;\nstart: 'x' ;\n");
        Files.writeString(repo.resolve("mod-a/pom.xml"), pom);
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        // the antlr4-runtime artifact resolves from the real local repository
        // (the resolver seam already relies on the same machine-local repo)
        model.setLocalRepo(System.getProperty("user.home") + "/.m2/repository");
        model.addModule(mod);
        return model;
    }

    // ------------------------------------------------------------------
    // extraction + hash sensitivity
    // ------------------------------------------------------------------

    @Test
    void extractsInputsAndSignature(@TempDir Path repo) throws Exception {
        IbModule mod = module(repo);
        IbModel model = model(repo, mod, POM);
        CodegenFreshness.Spec spec = CodegenFreshness.extractAntlr4(mod, model);
        assertNotNull(spec, "antlr4 closure must be extractable");
        assertEquals(1, spec.inputFiles().size());
        assertTrue(spec.inputFiles().get(0).getFileName().toString().equals("G.g4"));
        String h1 = CodegenFreshness.inputsHash(spec, repo.resolve("mod-a"));
        String h2 = CodegenFreshness.inputsHash(spec, repo.resolve("mod-a"));
        assertEquals(h1, h2, "hash must be stable within an unchanged input set");
    }

    @Test
    void pluginManagementOnlyPomYieldsNoSpec(@TempDir Path repo) throws Exception {
        // review F-nop-ib-part2-04: a plugin declared only under
        // build/pluginManagement never executes codegen — extracting a Spec
        // from it produced a perpetual "no stored codegen fingerprint" stale
        // verdict against modules that should never generate anything
        IbModule mod = new IbModule();
        mod.setGroupId("g");
        mod.setArtifactId("mod-a");
        mod.setVersion("1.0");
        mod.setPackaging("jar");
        mod.setBasedir("mod-a");
        Files.createDirectories(repo.resolve("mod-a"));
        Files.writeString(repo.resolve("mod-a/pom.xml"), """
                <project>
                  <build>
                    <pluginManagement>
                      <plugins>
                        <plugin>
                          <groupId>org.antlr</groupId>
                          <artifactId>antlr4-maven-plugin</artifactId>
                          <version>4.13.2</version>
                        </plugin>
                      </plugins>
                    </pluginManagement>
                  </build>
                </project>
                """);
        IbModel m = new IbModel();
        m.setRepoRoot(repo.toString());
        m.addModule(mod);
        assertNull(CodegenFreshness.extractAntlr4(mod, m));
    }

    @Test
    void hashChangesOnGrammarEditAndConfigFlip(@TempDir Path repo) throws Exception {
        IbModule mod = module(repo);
        IbModel model = model(repo, mod, POM);
        Path basedir = repo.resolve("mod-a");
        CodegenFreshness.Spec spec = CodegenFreshness.extractAntlr4(mod, model);
        String before = CodegenFreshness.inputsHash(spec, basedir);

        // grammar content edit is a generator-input change
        Files.writeString(repo.resolve("mod-a/src/main/antlr4/a/G.g4"),
                "grammar G;\nstart: 'y' ;\n");
        // deterministic mtime granularity guard (no wall-clock wait)
        bumpMtime(repo.resolve("mod-a/src/main/antlr4/a/G.g4"));
        CodegenFreshness.Spec afterEdit = CodegenFreshness.extractAntlr4(mod, model);
        assertNotEquals(before, CodegenFreshness.inputsHash(afterEdit, basedir),
                "grammar content edit must change the input hash");

        // configuration flip is a generator-input change too
        String pomFlipped = POM.replace("<visitor>false</visitor>", "<visitor>true</visitor>");
        IbModule mod2 = module(repo);
        Files.writeString(repo.resolve("mod-a/pom.xml"), pomFlipped);
        CodegenFreshness.Spec afterConfig = CodegenFreshness.extractAntlr4(mod2, model);
        assertNotEquals(CodegenFreshness.inputsHash(afterEdit, basedir),
                CodegenFreshness.inputsHash(afterConfig, basedir),
                "listener/visitor configuration flip must change the input hash");
    }

    // ------------------------------------------------------------------
    // three-state judgement
    // ------------------------------------------------------------------

    @Test
    void staleReasonThreeStates(@TempDir Path repo) throws Exception {
        IbModule mod = module(repo);
        IbModel model = model(repo, mod, POM);
        Path basedir = repo.resolve("mod-a");
        List<Path> outputs = List.of(repo.resolve(
                "mod-a/target/generated-sources/antlr4/a/Gen.java"));

        // state 1: no fingerprint yet → stale
        String r1 = CodegenFreshness.staleReason(mod, model, outputs);
        assertNotNull(r1);
        assertTrue(r1.contains("no stored codegen fingerprint"), r1);

        // save fingerprint → fresh
        CodegenFreshness.Spec spec = CodegenFreshness.extractAntlr4(mod, model);
        new io.nop.ib.tasks.TaskFingerprint(CodegenFreshness.inputsHash(spec, basedir),
                outputs.stream().map(f -> basedir.relativize(f).toString().replace('\\', '/'))
                        .sorted().toList())
                .save(basedir, CodegenFreshness.FP_TASK_NAME);
        assertNull(CodegenFreshness.staleReason(mod, model, outputs),
                "unchanged inputs + matching fingerprint must be fresh");

        // state 2: grammar edit → stale with the input-change reason
        Files.writeString(repo.resolve("mod-a/src/main/antlr4/a/G.g4"),
                "grammar G;\nstart: 'z' ;\n");
        bumpMtime(repo.resolve("mod-a/src/main/antlr4/a/G.g4"));
        String r2 = CodegenFreshness.staleReason(mod, model, outputs);
        assertNotNull(r2);
        assertTrue(r2.contains("generator inputs changed"), r2);

        // state 3: outputs drifted (product deleted) → stale even with matching inputs
        CodegenFreshness.saveFingerprint(mod, model, outputs);
        Files.delete(repo.resolve("mod-a/target/generated-sources/antlr4/a/Gen.java"));
        String r3 = CodegenFreshness.staleReason(mod, model, List.of());
        assertNotNull(r3);
        assertTrue(r3.contains("product set drifted"), r3);
    }

    /** Deterministic mtime granularity guard: pushes the file mtime 1 minute forward
     *  without any wall-clock wait, so mtime-sensitive hashes observe the edit. */
    private static void bumpMtime(Path p) throws java.io.IOException {
        Files.setLastModifiedTime(p,
                FileTime.fromMillis(Files.getLastModifiedTime(p).toMillis() + 60_000L));
    }

    private static void assertNotEquals(Object a, Object b, String msg) {
        org.junit.jupiter.api.Assertions.assertNotEquals(a, b, msg);
    }

    // ------------------------------------------------------------------
    // executor wiring: stale → delegate once → fingerprint keeps fast path
    // ------------------------------------------------------------------

    @Test
    void executorDelegatesOnceThenFastPath(@TempDir Path repo) throws Exception {
        IbModule mod = module(repo);
        IbModel model = model(repo, mod, POM);
        AtomicInteger mavenDelegations = new AtomicInteger();

        IncrementalCompileExecutor executor =
                new IncrementalCompileExecutor(model, new UnitIndexStore(repo), true);
        executor.setMavenRunnerForTest((args, out, err) -> {
            mavenDelegations.incrementAndGet();
            return 0;
        });
        executor.setCodegenToolResolverForTest(version -> {
            // the complete antlr4 tool artifact in the local repository (the
            // same artifact the maven plugin itself resolves)
            Path p = Path.of(System.getProperty("user.home"), ".m2/repository",
                    "org/antlr/antlr4", version, "antlr4-" + version + ".jar");
            return Files.isRegularFile(p) ? p : null;
        });

        PlanResult plan = new PlanResult();
        plan.setCompileModules(List.of("mod-a"));
        plan.getCompileFiles().put("mod-a", List.of("mod-a/src/main/java/a/Use.java"));
        IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(plan);

        assertTrue(outcome.isSuccess(), "outcome must succeed, diagnostics="
                + executor.getDiagnostics());
        assertEquals(0, mavenDelegations.get(),
                "antlr regeneration must run on ib's own channel, not Maven");
        assertEquals("antlr-tool", executor.codegenChannelOf("mod-a"),
                "receipt: first run must record the antlr-tool regeneration channel");
        assertTrue(Files.isRegularFile(repo.resolve(
                        "mod-a/target/nop-ib/tasks/" + CodegenFreshness.FP_TASK_NAME + ".fp.json")),
                "fresh fingerprint must be saved after regeneration");
        assertTrue(Files.isRegularFile(repo.resolve(
                        "mod-a/target/generated-sources/antlr4/a/GParser.java")),
                "the regenerator must produce the generated parser source");

        // second round: unchanged inputs → no regeneration at all
        IncrementalCompileExecutor executor2 =
                new IncrementalCompileExecutor(model, new UnitIndexStore(repo), true);
        executor2.setCodegenToolResolverForTest(version -> null);
        PlanResult plan2 = new PlanResult();
        plan2.setCompileModules(List.of("mod-a"));
        plan2.getCompileFiles().put("mod-a", List.of("mod-a/src/main/java/a/Use.java"));
        IncrementalCompileExecutor.CompileOutcome outcome2 = executor2.compile(plan2);
        assertTrue(outcome2.isSuccess(), "second outcome must succeed, diagnostics="
                + executor2.getDiagnostics());
        assertNull(executor2.codegenChannelOf("mod-a"),
                "fresh fingerprint must skip regeneration on the next run");
    }

    @Test
    void grammarOnlyChangeClassifiesGenOrModel(@TempDir Path repo) {
        io.nop.ib.scope.ChangeClassifier classifier = new io.nop.ib.scope.ChangeClassifier();
        assertEquals(io.nop.ib.scope.ChangeClassifier.Kind.GEN_OR_MODEL,
                classifier.classify("mod-a/src/main/antlr4/a/G.g4", false, false,
                        false, false, null),
                "grammar files under src/main/antlr4 are generator inputs, not resources");
        assertEquals(io.nop.ib.scope.ChangeClassifier.Kind.GEN_OR_MODEL,
                classifier.classify("mod-a/src/main/antlr4/a/G.tokens", false, false,
                        false, false, null),
                "token vocab payloads under the antlr4 source dir are generator inputs");
    }
}
