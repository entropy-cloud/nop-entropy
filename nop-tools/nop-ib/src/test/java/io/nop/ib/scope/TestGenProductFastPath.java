package io.nop.ib.scope;

import io.nop.ib.compile.IncrementalCompileExecutor;
import io.nop.ib.index.UnitIndexStore;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.scope.PlanResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2026-12-04: {@code _gen} java in a module WITHOUT a before-compile task is a
 * checked-in product with no generator wired into its Maven build — it must
 * compile on the fast path (MAIN_JAVA), never route to a Maven fallback that
 * regenerates nothing. Task-owning modules keep GEN_OR_MODEL (task owns it).
 */
class TestGenProductFastPath {

    private static final String GEN_JAVA = """
            package a;

            public class GenBean {
                public int value() {
                    return 1;
                }
            }
            """;

    private static final String POM_NO_PLUGIN = "<project><build></build></project>";

    private IbModel model(@TempDir Path repo) throws Exception {
        Path gen = repo.resolve("mod-a/src/main/java/a/_gen");
        Files.createDirectories(gen);
        Files.writeString(gen.resolve("GenBean.java"), GEN_JAVA);
        Files.writeString(repo.resolve("mod-a/pom.xml"), POM_NO_PLUGIN);

        IbModule mod = new IbModule();
        mod.setGroupId("g");
        mod.setArtifactId("mod-a");
        mod.setVersion("1.0");
        mod.setPackaging("jar");
        mod.setBasedir("mod-a");
        mod.setSourceDir("mod-a/src/main/java");
        mod.setOutputDir("mod-a/target/classes");
        mod.setExternalArtifacts(List.of());

        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.setLocalRepo(repo.resolve("local-repo").toString());
        model.addModule(mod);
        return model;
    }

    @Test
    void genJavaInNonTaskModuleClassifiesAsMainJava() {
        ChangeClassifier classifier = new ChangeClassifier();
        // module WITHOUT a before-compile task: _gen java is a plain source
        assertEquals(ChangeClassifier.Kind.MAIN_JAVA, classifier.classify(
                "mod-a/src/main/java/a/_gen/GenBean.java", true, false, false, false, false));
        // module WITH a before-compile task: the task owns regeneration
        assertEquals(ChangeClassifier.Kind.GEN_OR_MODEL, classifier.classify(
                "mod-a/src/main/java/a/_gen/GenBean.java", true, false, false, false, true));
        // legacy 5-arg form keeps historical behavior
        assertEquals(ChangeClassifier.Kind.GEN_OR_MODEL, classifier.classify(
                "mod-a/src/main/java/a/_gen/GenBean.java", true, false, false, false));
    }

    @Test
    void genProductCompilesOnFastPathInNonTaskModule(@TempDir Path repo) throws Exception {
        IbModel model = model(repo);
        IncrementalCompileExecutor executor = new IncrementalCompileExecutor(
                model, new UnitIndexStore(repo), true, moduleId -> false);

        PlanResult plan = new PlanResult();
        plan.setCompileModules(List.of("mod-a"));
        plan.getCompileFiles().put("mod-a",
                List.of("mod-a/src/main/java/a/_gen/GenBean.java"));

        IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(plan);
        assertTrue(outcome.isSuccess(), "outcome must succeed, diagnostics="
                + executor.getDiagnostics());
        assertTrue(Files.isRegularFile(
                        repo.resolve("mod-a/target/classes/a/GenBean.class")),
                "_gen product must be compiled on the fast path");
        assertTrue(outcome.getMavenRebuilt().isEmpty(),
                "no Maven fallback may occur for a non-task _gen module");
    }
}
