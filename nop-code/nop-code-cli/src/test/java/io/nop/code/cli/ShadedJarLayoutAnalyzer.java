package io.nop.code.cli;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Pure packaging-layout rules for the shaded CLI jar (design §3.1).
 *
 * <p>Why the input side: maven-shade-plugin keeps the first copy of an untransformed resource
 * and only logs the duplicate at DEBUG level, so a duplicate {@code _vfs} path is invisible in
 * the output jar. The check therefore runs on the shade input set (module output directories and
 * runtime artifacts) and the output assertions only prove that the merge kept exactly that set.
 *
 * <p>This class is test support only: {@link ShadedJarLayoutIT} feeds it the real package output
 * and runtime classpath, {@code TestShadedJarLayoutAnalyzer} feeds it synthetic entries.
 */
final class ShadedJarLayoutAnalyzer {
    static final String ROOT_APPLICATION_YAML = "application.yaml";
    static final String ROOT_LOGBACK_XML = "logback.xml";
    static final Set<String> ROOT_CONFIG_NAMES = Set.of(ROOT_APPLICATION_YAML, ROOT_LOGBACK_XML);

    private static final String VFS_PREFIX = "_vfs/";
    private static final String SERVICES_PREFIX = "META-INF/services/";
    private static final String MODULE_MARKER_SUFFIX = "/_module";

    private ShadedJarLayoutAnalyzer() {
    }

    /** One classpath element: a module output directory or a jar, keyed by path relative to its root. */
    record InputArtifact(String name, Map<String, byte[]> entries) {
    }

    record InputScan(int artifactCount,
                     Map<String, List<String>> vfsSources,
                     Map<String, List<Long>> vfsSizes,
                     Map<String, List<String>> rootConfigSources,
                     Map<String, Set<String>> serviceProviders,
                     List<String> problems) {
        boolean ok() {
            return problems.isEmpty();
        }

        int duplicatedVfsPaths() {
            int count = 0;
            for (List<String> sources : vfsSources.values()) {
                if (sources.size() > 1) {
                    count++;
                }
            }
            return count;
        }

        int duplicatedModuleMarkers() {
            int count = 0;
            for (Map.Entry<String, List<String>> entry : vfsSources.entrySet()) {
                if (entry.getValue().size() > 1 && isModuleMarker(entry.getKey())) {
                    count++;
                }
            }
            return count;
        }
    }

    record OutputCheck(List<String> duplicateEntries,
                       Set<String> vfsPaths,
                       Map<String, Set<String>> serviceProviders,
                       List<String> problems) {
        boolean ok() {
            return problems.isEmpty();
        }
    }

    /**
     * Scans the shade input set. {@code primaryArtifact} is the CLI module itself: it is the only
     * artifact allowed to contribute a root {@code application.yaml}/{@code logback.xml}.
     */
    static InputScan scanInputs(List<InputArtifact> artifacts, String primaryArtifact) {
        Map<String, List<String>> vfsSources = new TreeMap<>();
        Map<String, List<Long>> vfsSizes = new TreeMap<>();
        Map<String, List<String>> rootConfigSources = new TreeMap<>();
        Map<String, Set<String>> serviceProviders = new TreeMap<>();
        List<String> problems = new ArrayList<>();

        for (InputArtifact artifact : artifacts) {
            for (Map.Entry<String, byte[]> entry : artifact.entries().entrySet()) {
                String path = entry.getKey();
                byte[] content = entry.getValue();
                if (path.startsWith(VFS_PREFIX) && !path.endsWith("/")) {
                    vfsSources.computeIfAbsent(path, key -> new ArrayList<>()).add(artifact.name());
                    vfsSizes.computeIfAbsent(path, key -> new ArrayList<>()).add((long) content.length);
                } else if (ROOT_CONFIG_NAMES.contains(path)) {
                    rootConfigSources.computeIfAbsent(path, key -> new ArrayList<>()).add(artifact.name());
                } else if (path.startsWith(SERVICES_PREFIX) && !path.endsWith("/")) {
                    serviceProviders.computeIfAbsent(path, key -> new LinkedHashSet<>())
                            .addAll(providerLines(content));
                }
            }
        }

        for (Map.Entry<String, List<String>> entry : vfsSources.entrySet()) {
            String path = entry.getKey();
            List<String> sources = entry.getValue();
            if (sources.size() < 2) {
                continue;
            }
            if (isModuleMarker(path)) {
                List<Long> sizes = vfsSizes.get(path);
                for (int i = 0; i < sizes.size(); i++) {
                    if (sizes.get(i) != 0L) {
                        problems.add("duplicate _module marker is not zero bytes: " + path
                                + " in " + sources.get(i) + " (" + sizes.get(i) + " bytes)");
                    }
                }
            } else {
                problems.add("duplicate _vfs resource: " + path + " in " + sources);
            }
        }

        for (Map.Entry<String, List<String>> entry : rootConfigSources.entrySet()) {
            List<String> sources = entry.getValue();
            if (!sources.equals(List.of(primaryArtifact))) {
                boolean foreign = sources.stream().anyMatch(source -> !source.equals(primaryArtifact));
                problems.add("root " + entry.getKey() + " must come from " + primaryArtifact
                        + " exactly once, found " + sources
                        + (foreign ? " (add an artifact-scoped shade filter for the foreign artifact)"
                        : ""));
            }
        }

        return new InputScan(artifacts.size(), vfsSources, vfsSizes, rootConfigSources,
                serviceProviders, problems);
    }

    /**
     * Asserts the output jar is exactly the merge of the scanned inputs: no duplicate entry, the
     * non-marker {@code _vfs} set equals the input unique set, one copy of each CLI root config
     * passed in {@code cliRootConfigs}, and every service file is the union of its input providers.
     */
    static OutputCheck checkOutput(List<String> allEntryNames,
                                   Map<String, byte[]> fileEntries,
                                   InputScan inputs,
                                   Map<String, byte[]> cliRootConfigs) {
        List<String> problems = new ArrayList<>();

        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String name : allEntryNames) {
            counts.merge(name, 1, Integer::sum);
        }
        List<String> duplicates = new ArrayList<>();
        counts.forEach((name, count) -> {
            if (count > 1) {
                duplicates.add(name + " x" + count);
            }
        });
        if (!duplicates.isEmpty()) {
            problems.add("duplicate zip entries: " + duplicates);
        }

        Set<String> vfsPaths = new TreeSet<>();
        for (String path : fileEntries.keySet()) {
            if (path.startsWith(VFS_PREFIX) && !path.endsWith("/")) {
                vfsPaths.add(path);
            }
        }
        Set<String> expectedVfs = new TreeSet<>(inputs.vfsSources().keySet());
        if (!vfsPaths.equals(expectedVfs)) {
            Set<String> missing = new TreeSet<>(expectedVfs);
            missing.removeAll(vfsPaths);
            Set<String> extra = new TreeSet<>(vfsPaths);
            extra.removeAll(expectedVfs);
            problems.add("output _vfs set differs from the input unique set: missing=" + missing
                    + " extra=" + extra);
        }
        if (expectedVfs.contains("_vfs/nop/code/_module")
                && !vfsPaths.contains("_vfs/nop/code/_module")) {
            problems.add("output is missing the _vfs/nop/code/_module marker");
        }

        for (Map.Entry<String, byte[]> entry : cliRootConfigs.entrySet()) {
            String name = entry.getKey();
            byte[] expected = entry.getValue();
            byte[] actual = fileEntries.get(name);
            if (actual == null) {
                problems.add("output is missing root " + name);
            } else if (!Arrays.equals(expected, actual)) {
                problems.add("output root " + name + " is not byte-identical to the CLI copy");
            }
        }

        Map<String, Set<String>> outputServices = new TreeMap<>();
        for (Map.Entry<String, byte[]> entry : fileEntries.entrySet()) {
            if (entry.getKey().startsWith(SERVICES_PREFIX) && !entry.getKey().endsWith("/")) {
                outputServices.put(entry.getKey(), providerLines(entry.getValue()));
            }
        }
        for (Map.Entry<String, Set<String>> entry : inputs.serviceProviders().entrySet()) {
            Set<String> actual = outputServices.get(entry.getKey());
            if (actual == null) {
                problems.add("output is missing service file " + entry.getKey());
            } else if (!actual.equals(entry.getValue())) {
                problems.add("service providers are not the input union for " + entry.getKey()
                        + ": expected " + entry.getValue() + " got " + actual);
            }
        }

        for (String name : fileEntries.keySet()) {
            if (name.matches("META-INF/[^/]+\\.(SF|DSA|RSA)")) {
                problems.add("signature file in output: " + name);
            }
        }

        return new OutputCheck(duplicates, vfsPaths, outputServices, problems);
    }

    static boolean isModuleMarker(String path) {
        return path.endsWith(MODULE_MARKER_SUFFIX);
    }

    static Set<String> providerLines(byte[] content) {
        Set<String> providers = new LinkedHashSet<>();
        for (String line : new String(content, StandardCharsets.UTF_8).split("\\R")) {
            String provider = line.trim();
            if (!provider.isEmpty() && !provider.startsWith("#")) {
                providers.add(provider);
            }
        }
        return providers;
    }
}
