package io.nop.ib.javac;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.module.ModuleFinder;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Oracle pins for {@link JavaCompilerFacade} (DF-13a / TEST-03):
 * uses {@link ModuleFinder#ofSystem()} + {@link Assumptions#assumeTrue} for
 * optional incubator-module tests and adds mandatory always-running tests for
 * {@code --release}, {@code -parameters}, and compile-error diagnostics.
 */
class TestFacadeAddModulesOracle {

    private static final String SRC = """
            import jdk.incubator.vector.ByteVector;

            public class IncubProbe {
                public int width() {
                    return ByteVector.SPECIES_PREFERRED.length();
                }
            }
            """;

    private record Fixture(Path src, Path out) {
    }

    private Fixture fixture(Path dir) throws Exception {
        Path src = dir.resolve("IncubProbe.java");
        Files.writeString(src, SRC);
        Path out = dir.resolve("out");
        Files.createDirectories(out);
        return new Fixture(src, out);
    }

    private boolean incubatorAvailable() {
        return ModuleFinder.ofSystem().find("jdk.incubator.vector").isPresent();
    }

    @Test
    void addModulesMirroredCompilesIncubatorImport(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue(incubatorAvailable(), "jdk.incubator.vector absent in this JDK image");
        Fixture f = fixture(dir);
        JavaCompilerFacade.CompileResult result = JavaCompilerFacade.compile(
                List.of(f.src().toFile()), f.out(), List.of(), null,
                null, "none", List.of(f.src().getParent().toFile()), false,
                List.of("jdk.incubator.vector"), false);
        assertTrue(result.success(), () -> "mirrored --add-modules must compile: " + result.diagnostics());
        assertTrue(Files.exists(f.out().resolve("IncubProbe.class")), "class product must exist");
    }

    @Test
    void withoutAddModulesPackageInvisible(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue(incubatorAvailable(), "jdk.incubator.vector absent in this JDK image");
        Fixture f = fixture(dir);
        JavaCompilerFacade.CompileResult result = JavaCompilerFacade.compile(
                List.of(f.src().toFile()), f.out(), List.of(), null,
                null, "none", List.of(f.src().getParent().toFile()), false,
                List.of(), false);
        assertFalse(result.success(), "without --add-modules the incubator import must fail");
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.contains("incubator")),
                () -> "diagnostics must name the incubator package: " + result.diagnostics());
    }

    /** Always-running pin: -parameters emits real MethodParameters attributes in bytecode. */
    @Test
    void parametersFlagPreservesParameterNamesInBytecode(@TempDir Path dir) throws Exception {
        Path src = dir.resolve("ParamProbe.java");
        Path out = dir.resolve("out");
        Files.createDirectories(out);
        Files.writeString(src, "public class ParamProbe { public int add(int leftOperand, int rightOperand) { return leftOperand + rightOperand; } }");
        JavaCompilerFacade.CompileResult result = JavaCompilerFacade.compile(
                List.of(src.toFile()), out, List.of(), "21",
                null, "none", List.of(dir.toFile()), true, List.of(), false);
        assertTrue(result.success(), () -> "compile failed: " + result.diagnostics());
        try (URLClassLoader cl = new URLClassLoader(new URL[]{out.toUri().toURL()}, null)) {
            Class<?> cls = cl.loadClass("ParamProbe");
            Method m = cls.getMethod("add", int.class, int.class);
            Parameter[] params = m.getParameters();
            assertEquals("leftOperand", params[0].getName());
            assertEquals("rightOperand", params[1].getName());
        }
    }

    /** Always-running pin: compile error returns success=false with file/line diagnostics. */
    @Test
    void syntaxErrorReportsDiagnosticsAndFails(@TempDir Path dir) throws Exception {
        Path src = dir.resolve("Broken.java");
        Path out = dir.resolve("out");
        Files.createDirectories(out);
        Files.writeString(src, "public class Broken { int x = \"not-an-int\"; }");
        JavaCompilerFacade.CompileResult result = JavaCompilerFacade.compile(
                List.of(src.toFile()), out, List.of(), "21",
                null, "none", List.of(dir.toFile()), false, List.of(), false);
        assertFalse(result.success(), "type error must fail compilation");
        assertFalse(result.diagnostics().isEmpty(), "diagnostics must be non-empty");
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.contains("Broken.java")),
                () -> "diagnostics must reference source file: " + result.diagnostics());
    }
}
