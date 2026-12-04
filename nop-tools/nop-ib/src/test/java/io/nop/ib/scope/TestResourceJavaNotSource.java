package io.nop.ib.scope;

import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression pins for the 2026-12-04 cobol-simulator defect: two same-named
 * default-package {@code MyStub.java} fixtures under
 * {@code src/test/resources/delta-examples/*}{@code /stubs/} were classified as
 * Java sources and compiled in one javac invocation ("类重复: MyStub").
 *
 * <p>The source-root membership decides compilation, not the file extension.
 * Resource fixtures keep their extension but stay resources (copy/dispatch
 * inputs), never compilation units.
 */
class TestResourceJavaNotSource {

    private final ChangeClassifier classifier = new ChangeClassifier();

    @Test
    void javaUnderTestResourcesIsATestResource() {
        assertEquals(ChangeClassifier.Kind.TEST_RESOURCE,
                classifier.classify("mod/src/test/resources/delta/stubs/MyStub.java",
                        false, false, false, true));
    }

    @Test
    void javaUnderMainResourcesIsAMainResource() {
        assertEquals(ChangeClassifier.Kind.MAIN_RESOURCE,
                classifier.classify("mod/src/main/resources/templates/Gen.java",
                        false, false, true, false));
    }

    @Test
    void javaOutsideAnyDeclaredRootIsOther() {
        assertEquals(ChangeClassifier.Kind.OTHER,
                classifier.classify("docs/examples/Snippet.java", false, false, false, false));
    }

    @Test
    void declaredSourceRootsStillClassifyAsJava() {
        assertEquals(ChangeClassifier.Kind.TEST_JAVA,
                classifier.classify("mod/src/test/java/a/MyStub.java", false, true, false, false));
        assertEquals(ChangeClassifier.Kind.MAIN_JAVA,
                classifier.classify("mod/src/main/java/a/Foo.java", true, false, false, false));
    }

    @Test
    void generatedSourcesRemainCompilationUnits() {
        assertEquals(ChangeClassifier.Kind.MAIN_JAVA,
                classifier.classify("mod/target/generated-sources/antlr4/a/Foo.java",
                        false, false, false, false));
    }

    @Test
    void resourceJavaNeverEntersTheCompilePlan() {
        IbModule module = new IbModule();
        module.setGroupId("g");
        module.setArtifactId("mod");
        module.setBasedir("mod");
        module.setSourceDir("mod/src/main/java");
        module.setTestSourceDir("mod/src/test/java");
        module.getTestResourceDirs().add("mod/src/test/resources");
        IbModel model = new IbModel();
        model.setRepoRoot("/repo");
        model.addModule(module);

        PlanResult plan = new ScopePlanner(model, new ModuleGraph(model), id -> null)
                .plan(List.of("mod/src/test/resources/delta/stubs/MyStub.java"), null, false);

        assertFalse(plan.getCompileFiles().containsKey("mod"),
                "resource .java fixture must not be a compile input: " + plan.getCompileFiles());
        assertTrue(plan.getCompileModules().contains("mod"),
                "the owning module stays in the coarse closure for resource widening");
    }
}
