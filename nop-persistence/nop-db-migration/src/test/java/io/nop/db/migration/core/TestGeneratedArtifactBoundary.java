/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Architecture gate A-GENERATED: {@code _gen} directories are generated artifacts.
 *
 * <p>Assertions are grouped by generator family (measured 2026-12-23):
 * <ul>
 *   <li>xdsl generation ({@code model/_gen}): {@code CPD-OFF} and
 *       {@code generate from /nop/schema/db-migration/migration.xdef};</li>
 *   <li>orm-entity template ({@code entity/_gen/_*}): {@code CPD-OFF} only;</li>
 *   <li>{@code NopDbMigrationChangePkBuilder}: a per-file exception, because the
 *       orm-entity template does not emit {@code CPD-OFF}. The exception is exact: if the
 *       marker appears, the exception must be deleted.</li>
 * </ul>
 *
 * <p>Also: markers may only appear under {@code _gen}, {@code _gen} packages may only be
 * imported by their gate package ({@code model} / {@code entity}), and
 * {@code nop-ib.tasks.json} must still declare the generated outputs.
 *
 * <p>Red proofs run on synthetic trees in {@code @TempDir}.
 */
class TestGeneratedArtifactBoundary {

    static final String CPD_OFF = "CPD-OFF";
    static final Pattern GENERATE_FROM = Pattern.compile("generate from\\s+(/nop/schema/\\S+)");
    static final String XDSL_GENERATE_FROM = "generate from /nop/schema/db-migration/migration.xdef";

    static final String MODEL_PACKAGE = "io.nop.db.migration.model";
    static final String ENTITY_PACKAGE = "io.nop.db.migration.entity";
    static final String PK_BUILDER =
            "io/nop/db/migration/entity/_gen/NopDbMigrationChangePkBuilder.java";

    static final ExceptionEntry PK_BUILDER_EXCEPTION = new ExceptionEntry(
            "nop-orm entity codegen template",
            "the orm-entity template does not emit CPD-OFF for the PK builder");

    static final List<String> REQUIRED_TASK_OUTPUTS = List.of(
            "src/main/java/**/_gen/**",
            "src/main/java/io/nop/db/migration/entity/**");

    @Test
    void testGeneratedMarkersLocationsAndImports() throws Exception {
        GeneratedCheck check = check(TestZeroBareJdbcSourceScan.realSourceRoot(), tasksFile());

        assertCoverage(check);
        assertEquals(List.of(), check.violations, String.join("\n", check.violations));
        assertEquals(47, check.xdslFiles.size(), "model/_gen xdsl files");
        assertEquals(3, check.ormEntityFiles.size(), "entity/_gen orm-entity files");
        assertEquals(List.of(PK_BUILDER), check.exceptionFiles);
        assertEquals(51, check.generatedFiles.size(), "total generated java files");
        assertEquals(0, check.entityGenerateFromCount,
                "the orm-entity family does not carry a generate-from marker today");
        assertFalse(PK_BUILDER_EXCEPTION.owner().isBlank());
        assertFalse(PK_BUILDER_EXCEPTION.reason().isBlank());
    }

    @Test
    void testXdslFamilyRequiresCpdOffAndGenerateFrom(@TempDir Path root) throws Exception {
        write(root, packageDir(MODEL_PACKAGE) + "/_gen/_A.java",
                generated(MODEL_PACKAGE + "._gen", "_A", CPD_OFF));
        GeneratedCheck noGen = check(root, tasksFile(root, REQUIRED_TASK_OUTPUTS));
        assertTrue(noGen.violations.stream().anyMatch(v -> v.contains("_A.java") && v.contains("generate from")),
                noGen.violations.toString());

        write(root, packageDir(MODEL_PACKAGE) + "/_gen/_A.java",
                generated(MODEL_PACKAGE + "._gen", "_A", XDSL_GENERATE_FROM));
        GeneratedCheck noCpd = check(root, tasksFile(root, REQUIRED_TASK_OUTPUTS));
        assertTrue(noCpd.violations.stream().anyMatch(v -> v.contains("_A.java") && v.contains(CPD_OFF)),
                noCpd.violations.toString());

        write(root, packageDir(MODEL_PACKAGE) + "/_gen/_A.java",
                generated(MODEL_PACKAGE + "._gen", "_A", CPD_OFF, XDSL_GENERATE_FROM));
        assertEquals(List.of(), check(root, tasksFile(root, REQUIRED_TASK_OUTPUTS)).violations);
    }

    @Test
    void testOrmEntityFamilyRequiresCpdOff(@TempDir Path root) throws Exception {
        write(root, packageDir(ENTITY_PACKAGE) + "/_gen/_B.java", generated(ENTITY_PACKAGE + "._gen", "_B"));
        GeneratedCheck missing = check(root, tasksFile(root, REQUIRED_TASK_OUTPUTS));
        assertTrue(missing.violations.stream().anyMatch(v -> v.contains("_B.java") && v.contains(CPD_OFF)),
                missing.violations.toString());

        write(root, packageDir(ENTITY_PACKAGE) + "/_gen/_B.java", generated(ENTITY_PACKAGE + "._gen", "_B", CPD_OFF));
        assertEquals(List.of(), check(root, tasksFile(root, REQUIRED_TASK_OUTPUTS)).violations);
    }

    @Test
    void testNonGeneratedFileMustNotCarryMarkers(@TempDir Path root) throws Exception {
        write(root, "io/nop/db/migration/render/Foo.java",
                "package io.nop.db.migration.render;\n\n// " + CPD_OFF + "\nclass Foo {\n}\n");
        GeneratedCheck cpd = check(root, tasksFile(root, REQUIRED_TASK_OUTPUTS));
        assertTrue(cpd.violations.stream().anyMatch(v -> v.contains("Foo.java") && v.contains(CPD_OFF)),
                cpd.violations.toString());

        write(root, "io/nop/db/migration/render/Foo.java",
                "package io.nop.db.migration.render;\n\n// " + XDSL_GENERATE_FROM + "\nclass Foo {\n}\n");
        GeneratedCheck generateFrom = check(root, tasksFile(root, REQUIRED_TASK_OUTPUTS));
        assertTrue(generateFrom.violations.stream()
                .anyMatch(v -> v.contains("Foo.java") && v.contains("generate from")),
                generateFrom.violations.toString());
    }

    @Test
    void testGeneratedPackageMayOnlyBeReferencedByItsGate(@TempDir Path root) throws Exception {
        write(root, packageDir(MODEL_PACKAGE) + "/_gen/_A.java",
                generated(MODEL_PACKAGE + "._gen", "_A", CPD_OFF, XDSL_GENERATE_FROM));
        write(root, "io/nop/db/migration/render/Foo.java",
                "package io.nop.db.migration.render;\n\n"
                        + "import io.nop.db.migration.model._gen._A;\n\nclass Foo {\n}\n");

        GeneratedCheck check = check(root, tasksFile(root, REQUIRED_TASK_OUTPUTS));
        assertTrue(check.violations.stream()
                .anyMatch(v -> v.contains("model._gen") && v.contains("render/Foo")),
                check.violations.toString());
    }

    @Test
    void testTaskDescriptorMustStillDeclareGeneratedOutputs(@TempDir Path root) throws Exception {
        write(root, packageDir(MODEL_PACKAGE) + "/_gen/_A.java",
                generated(MODEL_PACKAGE + "._gen", "_A", CPD_OFF, XDSL_GENERATE_FROM));

        GeneratedCheck missingGen = check(root, tasksFile(root,
                "src/main/java/io/nop/db/migration/entity/**"));
        assertTrue(missingGen.violations.stream()
                .anyMatch(v -> v.contains("src/main/java/**/_gen/**")), missingGen.violations.toString());

        GeneratedCheck missingEntity = check(root, tasksFile(root,
                "src/main/java/**/_gen/**"));
        assertTrue(missingEntity.violations.stream()
                .anyMatch(v -> v.contains("entity")), missingEntity.violations.toString());
    }

    @Test
    void testStalePkBuilderExceptionFails(@TempDir Path root) throws Exception {
        write(root, PK_BUILDER,
                generated(ENTITY_PACKAGE + "._gen", "NopDbMigrationChangePkBuilder", CPD_OFF));

        GeneratedCheck check = check(root, tasksFile(root, REQUIRED_TASK_OUTPUTS));
        assertTrue(check.violations.stream()
                .anyMatch(v -> v.contains("NopDbMigrationChangePkBuilder") && v.contains("exception")),
                check.violations.toString());
    }

    @Test
    void testCoverageFailsForAnEmptyTree(@TempDir Path emptyDir) throws Exception {
        GeneratedCheck empty = check(emptyDir, tasksFile(emptyDir, REQUIRED_TASK_OUTPUTS));

        assertEquals(0, empty.generatedFiles.size());
        assertThrows(AssertionError.class, () -> assertCoverage(empty));
    }

    // ------------------------------------------------------------------
    // Assertions
    // ------------------------------------------------------------------

    static void assertCoverage(GeneratedCheck check) {
        assertFalse(check.files.isEmpty(), "the gate scanned no files under " + check.root);
        assertTrue(check.files.size() >= 200,
                "the gate must scan the whole main source tree, but saw only " + check.files.size());
        assertFalse(check.generatedFiles.isEmpty(), "no _gen files were found under " + check.root);
        assertFalse(check.xdslFiles.isEmpty(), "the xdsl family is missing");
        assertFalse(check.ormEntityFiles.isEmpty(), "the orm-entity family is missing");
        assertEquals(List.of(PK_BUILDER), check.exceptionFiles);
        assertTrue(Files.isRegularFile(check.tasksFile), check.tasksFile.toString());
    }

    // ------------------------------------------------------------------
    // Checker
    // ------------------------------------------------------------------

    static GeneratedCheck check(Path sourceRoot, Path tasksFile) throws IOException {
        List<Path> files;
        try (Stream<Path> stream = Files.walk(sourceRoot)) {
            files = stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .collect(Collectors.toList());
        }

        List<String> xdslFiles = new ArrayList<>();
        List<String> ormEntityFiles = new ArrayList<>();
        List<String> exceptionFiles = new ArrayList<>();
        List<String> generatedFiles = new ArrayList<>();
        List<String> violations = new ArrayList<>();
        int entityGenerateFromCount = 0;

        for (Path file : files) {
            String relative = sourceRoot.relativize(file).toString().replace('\\', '/');
            String text = Files.readString(file, StandardCharsets.UTF_8);
            boolean hasCpdOff = text.contains(CPD_OFF);
            Matcher generateFrom = GENERATE_FROM.matcher(text);
            String generateFromTarget = generateFrom.find() ? generateFrom.group(1) : null;
            boolean underGen = isUnderGen(relative);
            String packageName = packageOf(text);

            Matcher imports = Pattern.compile(
                    "^\\s*import\\s+(?:static\\s+)?([\\w.$*]+)\\s*;", Pattern.MULTILINE).matcher(text);
            while (imports.find()) {
                String target = imports.group(1);
                int gen = target.indexOf("._gen.");
                if (gen < 0) {
                    continue;
                }
                String gate = target.substring(0, gen);
                if (packageName == null || !(packageName.equals(gate)
                        || packageName.startsWith(gate + "._gen"))) {
                    violations.add("generated package referenced outside its gate: "
                            + relative + " imports " + target);
                }
            }

            if (!underGen) {
                if (hasCpdOff) {
                    violations.add("marker " + CPD_OFF + " outside _gen: " + relative);
                }
                if (generateFromTarget != null) {
                    violations.add("marker generate from outside _gen: " + relative);
                }
                continue;
            }

            generatedFiles.add(relative);
            if (packageName == null || !isGenPackage(packageName)) {
                violations.add("generated file without a _gen package: " + relative + " package=" + packageName);
            }

            if (relative.equals(PK_BUILDER)) {
                exceptionFiles.add(relative);
                if (hasCpdOff) {
                    violations.add("stale exact exception: " + relative + " now has " + CPD_OFF
                            + "; delete the exception entry");
                }
                if (generateFromTarget != null) {
                    violations.add("stale exact exception: " + relative + " now has generate from; "
                            + "delete the exception entry");
                }
            } else if (relative.startsWith(packageDir(MODEL_PACKAGE) + "/_gen/")) {
                xdslFiles.add(relative);
                if (!hasCpdOff) {
                    violations.add("xdsl generated file is missing " + CPD_OFF + ": " + relative);
                }
                if (generateFromTarget == null) {
                    violations.add("xdsl generated file is missing generate from: " + relative);
                } else if (!text.contains(XDSL_GENERATE_FROM)) {
                    violations.add("xdsl generated file has an unexpected generate from target: "
                            + relative + " -> " + generateFromTarget);
                }
            } else if (relative.startsWith(packageDir(ENTITY_PACKAGE) + "/_gen/")) {
                ormEntityFiles.add(relative);
                if (!hasCpdOff) {
                    violations.add("orm-entity generated file is missing " + CPD_OFF + ": " + relative);
                }
                if (generateFromTarget != null) {
                    entityGenerateFromCount++;
                }
            } else {
                violations.add("unexpected generated family: " + relative);
            }
        }

        if (!Files.isRegularFile(tasksFile)) {
            violations.add("task descriptor not found: " + tasksFile);
        } else {
            String json = Files.readString(tasksFile, StandardCharsets.UTF_8);
            Matcher outputs = Pattern.compile("\"outputs\"\\s*:\\s*\\[(.*?)\\]", Pattern.DOTALL)
                    .matcher(json);
            if (!outputs.find()) {
                violations.add("task descriptor has no outputs: " + tasksFile);
            } else {
                for (String required : REQUIRED_TASK_OUTPUTS) {
                    if (!outputs.group(1).contains("\"" + required + "\"")) {
                        violations.add("task descriptor no longer declares output " + required);
                    }
                }
            }
        }

        return new GeneratedCheck(sourceRoot, tasksFile, files, generatedFiles, xdslFiles,
                ormEntityFiles, exceptionFiles, entityGenerateFromCount, violations);
    }

    private static boolean isUnderGen(String relative) {
        return relative.contains("/_gen/") || relative.startsWith("_gen/");
    }

    private static boolean isGenPackage(String packageName) {
        return packageName.contains("._gen") || packageName.endsWith("._gen");
    }

    private static String packageOf(String text) {
        Matcher matcher = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE)
                .matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    static Path tasksFile() {
        return TestZeroBareJdbcSourceScan.moduleRoot().resolve("nop-ib.tasks.json")
                .toAbsolutePath().normalize();
    }

    private static Path tasksFile(Path root, List<String> outputs) throws IOException {
        return tasksFile(root, outputs.toArray(new String[0]));
    }

    private static Path tasksFile(Path root, String... outputs) throws IOException {
        StringBuilder json = new StringBuilder("[\n  {\n    \"name\": \"fixture\",\n"
                + "    \"outputs\": [\n");
        for (int i = 0; i < outputs.length; i++) {
            json.append("      \"").append(outputs[i]).append("\"")
                    .append(i + 1 < outputs.length ? "," : "").append("\n");
        }
        json.append("    ]\n  }\n]\n");
        Path file = root.resolve("nop-ib.tasks.json");
        Files.writeString(file, json.toString(), StandardCharsets.UTF_8);
        return file;
    }

    private static String packageDir(String packageName) {
        return packageName.replace('.', '/');
    }

    private static String generated(String packageName, String name, String... markers) {        StringBuilder text = new StringBuilder("package ").append(packageName).append(";\n\n");
        for (String marker : markers) {
            text.append("// ").append(marker).append("\n");
        }
        text.append("class ").append(name).append(" {\n}\n");
        return text.toString();
    }

    private static Path write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    record ExceptionEntry(String owner, String reason) {
    }

    static final class GeneratedCheck {
        final Path root;
        final Path tasksFile;
        final List<Path> files;
        final List<String> generatedFiles;
        final List<String> xdslFiles;
        final List<String> ormEntityFiles;
        final List<String> exceptionFiles;
        final int entityGenerateFromCount;
        final List<String> violations;

        GeneratedCheck(Path root, Path tasksFile, List<Path> files, List<String> generatedFiles,
                       List<String> xdslFiles, List<String> ormEntityFiles,
                       List<String> exceptionFiles, int entityGenerateFromCount,
                       List<String> violations) {
            this.root = root;
            this.tasksFile = tasksFile;
            this.files = files;
            this.generatedFiles = generatedFiles;
            this.xdslFiles = xdslFiles;
            this.ormEntityFiles = ormEntityFiles;
            this.exceptionFiles = exceptionFiles;
            this.entityGenerateFromCount = entityGenerateFromCount;
            this.violations = violations;
        }
    }
}
