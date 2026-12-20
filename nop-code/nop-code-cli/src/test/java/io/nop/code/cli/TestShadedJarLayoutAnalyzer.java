package io.nop.code.cli;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Synthetic coverage for the pure packaging rules in {@link ShadedJarLayoutAnalyzer}: the real
 * runtime closure is checked by {@link ShadedJarLayoutIT}, while every branch here is exercised
 * without depending on what today's dependency closure happens to contain.
 */
class TestShadedJarLayoutAnalyzer {
    private static final String CLI = "nop-code-cli";
    private static final String VFS = "_vfs/nop/code/beans/app-service.beans.xml";
    private static final String MODULE = "_vfs/nop/code/_module";

    @Test
    void uniqueInputsWithRepeatedModuleMarkerAreAccepted() {
        List<ShadedJarLayoutAnalyzer.InputArtifact> artifacts = List.of(
                artifact(CLI, entries(
                        MODULE, "",
                        "_vfs/nop/code/beans/app-service.beans.xml", "<beans/>",
                        "application.yaml", "cli",
                        "logback.xml", "cli-log",
                        "META-INF/services/io.nop.core.initialize.ICoreInitializer", "a.Init")),
                artifact("nop-code-service", entries(
                        MODULE, "",
                        "_vfs/nop/code/beans/_service.beans.xml", "<beans/>",
                        "META-INF/services/io.nop.core.initialize.ICoreInitializer", "b.Init")));

        ShadedJarLayoutAnalyzer.InputScan scan = ShadedJarLayoutAnalyzer.scanInputs(artifacts, CLI);

        assertTrue(scan.ok(), scan.problems().toString());
        assertEquals(2, scan.artifactCount());
        assertEquals(1, scan.duplicatedVfsPaths(), "only the _module marker repeats");
        assertEquals(1, scan.duplicatedModuleMarkers());
        assertEquals(List.of(CLI), scan.rootConfigSources().get("application.yaml"));
        assertEquals(List.of(CLI), scan.rootConfigSources().get("logback.xml"));
        assertEquals(List.of("a.Init", "b.Init"),
                new ArrayList<>(scan.serviceProviders()
                        .get("META-INF/services/io.nop.core.initialize.ICoreInitializer")));
    }

    @Test
    void duplicateNonModuleVfsIsRejectedAndNamed() {
        List<ShadedJarLayoutAnalyzer.InputArtifact> artifacts = List.of(
                artifact(CLI, entries(VFS, "<cli/>")),
                artifact("nop-code-service", entries(VFS, "<service/>")));

        ShadedJarLayoutAnalyzer.InputScan scan = ShadedJarLayoutAnalyzer.scanInputs(artifacts, CLI);

        assertFalse(scan.ok());
        String problem = singleProblem(scan.problems());
        assertTrue(problem.contains(VFS), problem);
        assertTrue(problem.contains(CLI), problem);
        assertTrue(problem.contains("nop-code-service"), problem);
    }

    @Test
    void moduleMarkerMustBeZeroBytes() {
        List<ShadedJarLayoutAnalyzer.InputArtifact> artifacts = List.of(
                artifact(CLI, entries(MODULE, "")),
                artifact("nop-code-service", entries(MODULE, "not-empty")));

        ShadedJarLayoutAnalyzer.InputScan scan = ShadedJarLayoutAnalyzer.scanInputs(artifacts, CLI);

        assertFalse(scan.ok());
        String problem = singleProblem(scan.problems());
        assertTrue(problem.contains(MODULE), problem);
        assertTrue(problem.contains("not zero bytes"), problem);
        assertTrue(problem.contains("nop-code-service"), problem);
    }

    @Test
    void dependencyRootConfigurationIsRejected() {
        List<ShadedJarLayoutAnalyzer.InputArtifact> artifacts = List.of(
                artifact(CLI, entries("application.yaml", "cli")),
                artifact("nop-log-logback", entries("logback.xml", "dependency")));

        ShadedJarLayoutAnalyzer.InputScan scan = ShadedJarLayoutAnalyzer.scanInputs(artifacts, CLI);

        assertFalse(scan.ok());
        String problems = String.join("\n", scan.problems());
        assertTrue(problems.contains("root logback.xml"), problems);
        assertTrue(problems.contains("nop-log-logback"), problems);
        assertTrue(problems.contains("artifact-scoped shade filter"), problems);
    }

    @Test
    void outputVfsSetMustEqualInputUniqueSet() {
        ShadedJarLayoutAnalyzer.InputScan scan = ShadedJarLayoutAnalyzer.scanInputs(List.of(
                artifact(CLI, entries(MODULE, "", VFS, "<vfs/>"))), CLI);
        assertTrue(scan.ok(), scan.problems().toString());

        Map<String, byte[]> output = entries(MODULE, "", VFS, "<vfs/>", "application.yaml", "cli");
        ShadedJarLayoutAnalyzer.OutputCheck ok = ShadedJarLayoutAnalyzer.checkOutput(
                new ArrayList<>(output.keySet()), output, scan, Map.of("application.yaml", bytes("cli")));
        assertTrue(ok.ok(), ok.problems().toString());

        Map<String, byte[]> extra = entries(MODULE, "", VFS, "<vfs/>",
                "_vfs/nop/code/beans/extra.beans.xml", "<extra/>");
        ShadedJarLayoutAnalyzer.OutputCheck rejected = ShadedJarLayoutAnalyzer.checkOutput(
                new ArrayList<>(extra.keySet()), extra, scan, Map.of("application.yaml", bytes("cli")));
        assertFalse(rejected.ok());
        assertTrue(String.join("\n", rejected.problems()).contains("extra.beans.xml"), rejected.problems().toString());
    }

    @Test
    void outputRootConfigurationMustBeTheCliCopy() {
        ShadedJarLayoutAnalyzer.InputScan scan = ShadedJarLayoutAnalyzer.scanInputs(List.of(
                artifact(CLI, entries("application.yaml", "cli"))), CLI);

        Map<String, byte[]> output = entries("application.yaml", "something-else");
        ShadedJarLayoutAnalyzer.OutputCheck check = ShadedJarLayoutAnalyzer.checkOutput(
                new ArrayList<>(output.keySet()), output, scan, Map.of("application.yaml", bytes("cli")));

        assertFalse(check.ok());
        assertTrue(String.join("\n", check.problems()).contains("not byte-identical"), check.problems().toString());
    }

    @Test
    void outputServiceProvidersMustBeTheInputUnion() {
        List<ShadedJarLayoutAnalyzer.InputArtifact> artifacts = List.of(
                artifact("a", entries("META-INF/services/java.sql.Driver", "a.Driver")),
                artifact("b", entries("META-INF/services/java.sql.Driver", "b.Driver")));
        ShadedJarLayoutAnalyzer.InputScan scan = ShadedJarLayoutAnalyzer.scanInputs(artifacts, CLI);
        assertEquals(2, scan.serviceProviders().get("META-INF/services/java.sql.Driver").size());

        Map<String, byte[]> merged = entries("META-INF/services/java.sql.Driver", "a.Driver\nb.Driver\n");
        ShadedJarLayoutAnalyzer.OutputCheck ok = ShadedJarLayoutAnalyzer.checkOutput(
                new ArrayList<>(merged.keySet()), merged, scan, Map.of());
        assertTrue(ok.ok(), ok.problems().toString());

        Map<String, byte[]> partial = entries("META-INF/services/java.sql.Driver", "a.Driver\n");
        ShadedJarLayoutAnalyzer.OutputCheck rejected = ShadedJarLayoutAnalyzer.checkOutput(
                new ArrayList<>(partial.keySet()), partial, scan, Map.of());
        assertFalse(rejected.ok());
        assertTrue(String.join("\n", rejected.problems()).contains("not the input union"),
                rejected.problems().toString());
    }

    @Test
    void duplicateOutputEntriesAreRejected() {
        ShadedJarLayoutAnalyzer.InputScan scan = ShadedJarLayoutAnalyzer.scanInputs(
                List.of(artifact(CLI, entries())), CLI);
        List<String> names = List.of("_vfs/nop/code/_module", "_vfs/nop/code/_module");
        Map<String, byte[]> entries = entries("_vfs/nop/code/_module", "");

        ShadedJarLayoutAnalyzer.OutputCheck check =
                ShadedJarLayoutAnalyzer.checkOutput(names, entries, scan, Map.of());

        assertFalse(check.ok());
        assertEquals(List.of("_vfs/nop/code/_module x2"), check.duplicateEntries());
    }

    private static String singleProblem(List<String> problems) {
        assertEquals(1, problems.size(), problems.toString());
        return problems.get(0);
    }

    private static ShadedJarLayoutAnalyzer.InputArtifact artifact(String name, Map<String, byte[]> entries) {
        return new ShadedJarLayoutAnalyzer.InputArtifact(name, entries);
    }

    /** Ordered path to UTF-8 bytes map; directory names end with "/" like real zip entries. */
    private static Map<String, byte[]> entries(Object... pairs) {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            entries.put((String) pairs[i], bytes((String) pairs[i + 1]));
        }
        return entries;
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
