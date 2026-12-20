package io.nop.code.cli;

import io.nop.code.cli.ShadedJarLayoutAnalyzer.InputArtifact;
import io.nop.code.cli.ShadedJarLayoutAnalyzer.InputScan;
import io.nop.code.cli.ShadedJarLayoutAnalyzer.OutputCheck;
import io.nop.core.lang.json.JsonTool;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Packaging invariants of the shaded CLI jar (design §3.1).
 *
 * <p>The class name deliberately does not match the surefire default includes: it is an
 * integration test that needs the {@code package} output and the runtime classpath export, and it
 * is run explicitly through {@code ib-run test --class nop-code-cli:io.nop.code.cli.ShadedJarLayoutIT}.
 * A missing jar or classpath export is a failure, never a skip.
 */
class ShadedJarLayoutIT {
    private static final String MAIN_CLASS = "io.nop.code.cli.NopCodeCliMain";
    private static final String PROJECT_VERSION = "1.0.0-SNAPSHOT";
    private static final String CLI_ARTIFACT = "nop-code-cli";

    private static Path moduleDir;
    private static Path jarPath;
    private static Path runtimeClasspathPath;

    @BeforeAll
    static void locateInputs() {
        moduleDir = Path.of("").toAbsolutePath().normalize();
        jarPath = moduleDir.resolve("target").resolve("nop-code.jar");
        runtimeClasspathPath = moduleDir.resolve("target").resolve("runtime-classpath.json");
        if (!Files.isRegularFile(jarPath)) {
            fail("shaded jar is missing: " + jarPath
                    + " (run ./mvnw -o -pl nop-code/nop-code-cli -am -Dmaven.test.skip=true package first)");
        }
        if (!Files.isRegularFile(runtimeClasspathPath)) {
            fail("runtime classpath export is missing: " + runtimeClasspathPath
                    + " (run ib-run classpath --module nop-code-cli --scope runtime --format raw --json first)");
        }
    }

    @Test
    void manifestCarriesEntryPointAndRealVersion() throws IOException {
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            Manifest manifest = jar.getManifest();
            assertNotNull(manifest, "shaded jar must carry a manifest");
            Attributes attributes = manifest.getMainAttributes();
            assertEquals(MAIN_CLASS, attributes.getValue(Attributes.Name.MAIN_CLASS));
            assertEquals(PROJECT_VERSION, attributes.getValue("Implementation-Version"),
                    "Implementation-Version must be the project version, not missing/dev");
        }
    }

    @Test
    void rootConfigurationComesFromCliOnly() throws IOException {
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            for (Map.Entry<String, byte[]> entry : cliRootConfigs().entrySet()) {
                ZipEntry zipEntry = jar.getEntry(entry.getKey());
                assertNotNull(zipEntry, "root " + entry.getKey() + " must be present exactly once");
                assertArrayEquals(entry.getValue(), readAll(jar, zipEntry),
                        "root " + entry.getKey() + " must be byte-identical to the CLI copy");
            }
        }
    }

    @Test
    void vfsIsPreservedWithModuleMarker() throws IOException {
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            ZipEntry moduleMarker = jar.getEntry("_vfs/nop/code/_module");
            assertNotNull(moduleMarker, "_vfs/nop/code/_module must be preserved");
            assertEquals(0, moduleMarker.getSize(), "_module is a zero-byte marker");

            boolean sample = jar.stream().anyMatch(e -> e.getName().startsWith("_vfs/nop/code/")
                    && !e.getName().equals("_vfs/nop/code/_module") && !e.isDirectory());
            assertTrue(sample, "at least one runtime _vfs resource must be preserved");
        }
    }

    @Test
    void noSignatureFilesAndNoDuplicateEntries() throws IOException {
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            Map<String, Integer> seen = new LinkedHashMap<>();
            List<String> signatures = new ArrayList<>();
            Enumeration<? extends ZipEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                seen.merge(name, 1, Integer::sum);
                if (name.matches("META-INF/[^/]+\\.(SF|DSA|RSA)")) {
                    signatures.add(name);
                }
            }
            assertTrue(signatures.isEmpty(), "signature files must be excluded: " + signatures);
            Set<String> duplicates = new LinkedHashSet<>();
            seen.forEach((name, count) -> {
                if (count > 1) {
                    duplicates.add(name + " x" + count);
                }
            });
            assertTrue(duplicates.isEmpty(), "duplicate zip entries: " + duplicates);
        }
    }

    @Test
    void runtimeInputsHaveNoIllegalVfsDuplicates() throws IOException {
        InputScan scan = scanRuntimeInputs();

        System.out.println("[shaded-jar] scanned " + scan.artifactCount() + " artifacts; _vfs paths="
                + scan.vfsSources().size() + "; duplicated paths=" + scan.duplicatedVfsPaths()
                + " (of which _module=" + scan.duplicatedModuleMarkers() + ")");

        assertTrue(scan.ok(), String.join("\n", scan.problems()));
        assertEquals(0, scan.duplicatedVfsPaths() - scan.duplicatedModuleMarkers(),
                "non-_module _vfs paths must be globally unique");
    }

    @Test
    void runtimeRootConfigurationHasNoDependencySideCopy() throws IOException {
        InputScan scan = scanRuntimeInputs();

        assertEquals(Map.of(
                        "application.yaml", List.of(CLI_ARTIFACT),
                        "logback.xml", List.of(CLI_ARTIFACT)),
                scan.rootConfigSources(),
                "root application.yaml/logback.xml may only come from the CLI itself; a dependency-side "
                        + "copy needs an artifact-scoped shade filter");
    }

    @Test
    void serviceProvidersAreTheInputUnion() throws IOException {
        List<InputArtifact> artifacts = readRuntimeArtifacts();
        InputScan scan = ShadedJarLayoutAnalyzer.scanInputs(artifacts, CLI_ARTIFACT);

        List<String> multiProvider = multiProviderServiceFiles(artifacts);
        assertFalse(multiProvider.isEmpty(),
                "the runtime closure is expected to contain at least one multi-provider service file");
        for (String path : multiProvider) {
            System.out.println("[shaded-jar] multi-provider service file " + path
                    + " merged providers=" + scan.serviceProviders().get(path));
        }

        OutputCheck check = checkOutput(scan);
        assertTrue(check.ok(), String.join("\n", check.problems()));
        for (String path : multiProvider) {
            assertTrue(check.serviceProviders().get(path).size() > 1,
                    "merged providers must survive for " + path);
        }
    }

    @Test
    void outputIsTheMergeOfTheScannedInputs() throws IOException {
        InputScan scan = scanRuntimeInputs();
        assertTrue(scan.ok(), String.join("\n", scan.problems()));

        OutputCheck check = checkOutput(scan);

        System.out.println("[shaded-jar] output _vfs paths=" + check.vfsPaths().size()
                + "; service files=" + check.serviceProviders().size());
        assertTrue(check.ok(), String.join("\n", check.problems()));
        assertTrue(check.duplicateEntries().isEmpty(), check.duplicateEntries().toString());
        writeScanReport(scan, check);
    }

    /** Persists the input-scan numbers as build evidence (target/ is not a source artifact). */
    private static void writeScanReport(InputScan scan, OutputCheck check) throws IOException {
        long nonZeroModuleMarkers = 0;
        for (Map.Entry<String, List<String>> entry : scan.vfsSources().entrySet()) {
            if (ShadedJarLayoutAnalyzer.isModuleMarker(entry.getKey()) && entry.getValue().size() > 1) {
                nonZeroModuleMarkers += scan.vfsSizes().get(entry.getKey()).stream()
                        .filter(size -> size != 0).count();
            }
        }
        List<String> lines = List.of(
                "artifacts=" + scan.artifactCount(),
                "vfsPaths=" + scan.vfsSources().size(),
                "duplicatedVfsPaths=" + scan.duplicatedVfsPaths(),
                "duplicatedModuleMarkers=" + scan.duplicatedModuleMarkers(),
                "nonModuleDuplicates=" + (scan.duplicatedVfsPaths() - scan.duplicatedModuleMarkers()),
                "nonZeroModuleMarkerSizes=" + nonZeroModuleMarkers,
                "rootConfigSources=" + scan.rootConfigSources(),
                "serviceFiles=" + scan.serviceProviders().size(),
                "multiProviderServiceFiles=" + multiProviderServiceFiles(readRuntimeArtifacts()),
                "outputVfsPaths=" + check.vfsPaths().size(),
                "outputServiceFiles=" + check.serviceProviders().size(),
                "duplicateOutputEntries=" + check.duplicateEntries());
        Files.write(moduleDir.resolve("target").resolve("shaded-jar-scan-report.txt"), lines);
    }

    private static OutputCheck checkOutput(InputScan scan) throws IOException {
        return ShadedJarLayoutAnalyzer.checkOutput(allOutputEntryNames(), outputFileEntries(), scan,
                cliRootConfigs());
    }

    private static InputScan scanRuntimeInputs() throws IOException {
        return ShadedJarLayoutAnalyzer.scanInputs(readRuntimeArtifacts(), CLI_ARTIFACT);
    }

    private static List<InputArtifact> readRuntimeArtifacts() throws IOException {
        List<InputArtifact> artifacts = new ArrayList<>();
        List<String> readThroughJar = new ArrayList<>();
        for (String entry : runtimeClasspathEntries()) {
            Path path = Path.of(entry);
            if (!Files.exists(path)) {
                fail("runtime classpath entry does not exist: " + entry);
            }
            String name = artifactName(path);
            Path contentRoot = path;
            if (Files.isDirectory(path) && !CLI_ARTIFACT.equals(name)) {
                Path packagedJar = packagedJar(path);
                if (packagedJar != null) {
                    contentRoot = packagedJar;
                    readThroughJar.add(name);
                }
            }
            artifacts.add(new InputArtifact(name, readRelevantEntries(contentRoot)));
        }
        System.out.println("[shaded-jar] reactor directories read through their packaged jar ("
                + "the actual shade input): " + readThroughJar.size());
        return artifacts;
    }

    /**
     * maven-jar-plugin does not copy every file from a module's classes directory (for example a
     * {@code _vfs/.../.gitignore}), while shade consumes the packaged jar during {@code package}.
     * Reading the jar keeps the input side identical to what was actually shaded instead of
     * reporting a false gap for a file that never entered the uber-jar.
     */
    private static Path packagedJar(Path classesDir) throws IOException {
        Path target = classesDir.getParent();
        List<Path> candidates = new ArrayList<>();
        try (Stream<Path> files = Files.list(target)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String name = file.getFileName().toString();
                if (name.endsWith(".jar") && !name.endsWith("-sources.jar")
                        && !name.endsWith("-javadoc.jar") && !name.endsWith("-tests.jar")
                        && !name.startsWith("original-")) {
                    candidates.add(file);
                }
            }
        }
        return candidates.size() == 1 ? candidates.get(0) : null;
    }

    /** Reads the ib classpath payload: terminal job snapshot, payload object or sequence. */
    private static List<String> runtimeClasspathEntries() throws IOException {
        Object root = JsonTool.parse(Files.readString(runtimeClasspathPath));
        List<String> entries = findEntries(root);
        if (entries == null) {
            fail("runtime classpath export has no payload.entries: " + runtimeClasspathPath);
        }
        assertFalse(entries.isEmpty(), "runtime classpath entries must not be empty");
        return entries;
    }

    private static List<String> findEntries(Object node) {
        if (node instanceof Map<?, ?> map) {
            Object entries = map.get("entries");
            if (entries instanceof List<?> list) {
                List<String> result = new ArrayList<>();
                for (Object item : list) {
                    result.add(String.valueOf(item));
                }
                return result;
            }
            for (Object value : map.values()) {
                List<String> found = findEntries(value);
                if (found != null) {
                    return found;
                }
            }
        } else if (node instanceof List<?> list) {
            for (Object value : list) {
                List<String> found = findEntries(value);
                if (found != null) {
                    return found;
                }
            }
        } else if (node instanceof String text) {
            // Defensive only: the payload is an object today, but a string payload must not be
            // silently treated as "empty classpath".
            try {
                return findEntries(JsonTool.parse(text));
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Map<String, byte[]> readRelevantEntries(Path entry) throws IOException {
        Map<String, byte[]> relevant = new LinkedHashMap<>();
        if (Files.isDirectory(entry)) {
            try (Stream<Path> files = Files.walk(entry)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    String path = entry.relativize(file).toString().replace(File.separatorChar, '/');
                    if (isRelevant(path)) {
                        relevant.put(path, Files.readAllBytes(file));
                    }
                }
            }
        } else if (Files.isRegularFile(entry)) {
            try (ZipFile zip = new ZipFile(entry.toFile())) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry zipEntry = entries.nextElement();
                    if (!zipEntry.isDirectory() && isRelevant(zipEntry.getName())) {
                        try (InputStream in = zip.getInputStream(zipEntry)) {
                            relevant.put(zipEntry.getName(), in.readAllBytes());
                        }
                    }
                }
            }
        }
        return relevant;
    }

    private static String artifactName(Path entry) {
        Path normalized = entry.toAbsolutePath().normalize();
        String name = normalized.getFileName().toString();
        Path parent = normalized.getParent();
        if (Files.isDirectory(normalized) && "classes".equals(name) && parent != null
                && "target".equals(parent.getFileName().toString()) && parent.getParent() != null) {
            return parent.getParent().getFileName().toString();
        }
        return name;
    }

    private static boolean isRelevant(String path) {
        return path.startsWith("_vfs/") || path.startsWith("META-INF/services/")
                || ShadedJarLayoutAnalyzer.ROOT_CONFIG_NAMES.contains(path);
    }

    /** Service files contributed by more than one artifact (real merge evidence). */
    private static List<String> multiProviderServiceFiles(List<InputArtifact> artifacts) {
        Map<String, Set<String>> sources = new LinkedHashMap<>();
        for (InputArtifact artifact : artifacts) {
            for (String path : artifact.entries().keySet()) {
                if (path.startsWith("META-INF/services/") && !path.endsWith("/")) {
                    sources.computeIfAbsent(path, key -> new LinkedHashSet<>()).add(artifact.name());
                }
            }
        }
        List<String> result = new ArrayList<>();
        sources.forEach((path, artifactsWithPath) -> {
            if (artifactsWithPath.size() > 1) {
                result.add(path);
            }
        });
        return result;
    }

    private static Map<String, byte[]> cliRootConfigs() throws IOException {
        Map<String, byte[]> configs = new LinkedHashMap<>();
        Path resources = moduleDir.resolve("src/main/resources");
        for (String name : ShadedJarLayoutAnalyzer.ROOT_CONFIG_NAMES) {
            configs.put(name, Files.readAllBytes(resources.resolve(name)));
        }
        return configs;
    }

    private static List<String> allOutputEntryNames() throws IOException {
        List<String> names = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                names.add(entries.nextElement().getName());
            }
        }
        return names;
    }

    /**
     * File entries of the shaded jar keyed by name. Bytes are read only for the entries the rules
     * inspect; every other name keeps an empty placeholder so signature detection and the entry
     * inventory still see the complete file set.
     */
    private static Map<String, byte[]> outputFileEntries() throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            Enumeration<? extends ZipEntry> zipEntries = zip.entries();
            while (zipEntries.hasMoreElements()) {
                ZipEntry zipEntry = zipEntries.nextElement();
                if (zipEntry.isDirectory()) {
                    continue;
                }
                byte[] content = new byte[0];
                if (isRelevant(zipEntry.getName())) {
                    try (InputStream in = zip.getInputStream(zipEntry)) {
                        content = in.readAllBytes();
                    }
                }
                entries.putIfAbsent(zipEntry.getName(), content);
            }
        }
        return entries;
    }

    private static byte[] readAll(JarFile jar, ZipEntry entry) throws IOException {
        try (InputStream in = jar.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }
}
