package io.nop.artifactpatch.core.layout;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * classpath.idx / layers.idx normalization (design §5.2, create-time
 * planNormalize; apply never rewrites). All results are plain entry
 * replacements expressed as normal ops by the caller.
 */
public final class IndexNormalizer {
    private IndexNormalizer() {
    }

    public record Coordinate(String group, String artifact, String classifier) {
        String key() {
            return group + ":" + artifact + ":" + classifier;
        }
    }

    /**
     * Overload with explicit vacated-slot coordinates and a lookup function for
     * addition coordinates (used by tests and by callers that pre-compute
     * coordinates for unchanged/known jars).
     */
    public static String rebuildClasspathIndexWithVacated(String oldIndexText,
            List<String> finalJars, java.util.function.Function<String, Coordinate> lookup,
            Map<String, Coordinate> vacatedCoords) {
        List<String> oldList = oldIndexText == null ? new ArrayList<>()
                : SpringBootLayouts.parseQuotedLines(oldIndexText, "classpath.idx");
        Map<String, Boolean> finalSet = new LinkedHashMap<>();
        for (String j : finalJars)
            finalSet.put(j, Boolean.TRUE);
        List<String> slots = new ArrayList<>();
        for (String old : oldList) {
            if (finalSet.containsKey(old)) {
                slots.add(old);
                finalSet.remove(old);
            } else {
                slots.add(null);
            }
        }
        List<String> additions = new ArrayList<>(finalSet.keySet());
        additions.sort((a, b) -> a.compareTo(b));
        List<String> unmatched = new ArrayList<>();
        for (String add : additions) {
            Coordinate addCoord = lookup.apply(add);
            // vacated coordinates may be keyed by path or by coordinate key;
            // match on the coordinate value itself
            if (addCoord != null && vacatedCoords.containsValue(addCoord)) {
                int idx = slots.indexOf(null);
                slots.set(idx, add);
            } else {
                unmatched.add(add);
            }
        }
        if (!vacatedCoords.isEmpty() && !unmatched.isEmpty())
            throw new ArtifactPatchException(ArtifactPatchErrors.CLASSPATH_AMBIGUOUS,
                    "classpath.idx slot inheritance ambiguous")
                    .param("vacated", vacatedCoords.keySet().toString())
                    .param("additions", unmatched.toString());
        slots.addAll(unmatched);
        StringBuilder sb = new StringBuilder();
        for (String slot : slots)
            sb.append("- \"").append(slot.replace("\"", "\\\"")).append("\"\n");
        return sb.toString();
    }

    /**
     * Rebuilds classpath.idx content for the final jar set (§5.2):
     * vacated slots are inherited by unique-coordinate replacements; leftover
     * additions are appended sorted; ambiguity fails with
     * {@code NJP-CLASSPATH-AMBIGUOUS}.
     *
     * @param oldIndexText  previous classpath.idx content (null = none)
     * @param finalJars     ordered final lib jar paths relative to the root
     * @param coordinates   jar path → Maven coordinate (parsed from pom.properties;
     *                      entries without a coordinate use a filename heuristic key)
     */
    public static String rebuildClasspathIndex(String oldIndexText, List<String> finalJars,
            Map<String, Coordinate> coordinates) {
        List<String> oldList = oldIndexText == null ? new ArrayList<>()
                : SpringBootLayouts.parseQuotedLines(oldIndexText, "classpath.idx");
        Map<String, Boolean> finalSet = new LinkedHashMap<>();
        for (String j : finalJars)
            finalSet.put(j, Boolean.TRUE);

        List<String> slots = new ArrayList<>();
        Map<String, Coordinate> vacated = new LinkedHashMap<>();
        for (String old : oldList) {
            if (finalSet.containsKey(old)) {
                slots.add(old);
                finalSet.remove(old);
            } else {
                Coordinate c = coordinates.get(old);
                if (c != null)
                    vacated.put(c.key(), c);
                slots.add(null); // vacated slot
            }
        }

        List<String> additions = new ArrayList<>(finalSet.keySet());
        additions.sort((a, b) -> a.compareTo(b));
        List<String> unmatched = new ArrayList<>();
        for (String add : additions) {
            Coordinate addCoord = coordinates.get(add);
            String match = null;
            if (addCoord != null && vacated.containsKey(addCoord.key())) {
                match = add;
                vacated.remove(addCoord.key());
            }
            if (match == null)
                unmatched.add(add);
            else {
                int idx = slots.indexOf(null);
                slots.set(idx, add);
            }
        }
        if (!vacated.isEmpty() && !unmatched.isEmpty()) {
            // leftover vacated slots AND leftover additions: ambiguity check —
            // only acceptable when the additions cannot prove a pure addition
            throw new ArtifactPatchException(ArtifactPatchErrors.CLASSPATH_AMBIGUOUS,
                    "classpath.idx slot inheritance ambiguous")
                    .param("vacated", vacated.keySet().toString())
                    .param("additions", unmatched.toString());
        }
        for (String add : unmatched)
            slots.add(add);
        StringBuilder sb = new StringBuilder();
        for (String slot : slots)
            sb.append("- \"").append(slot.replace("\"", "\\\"")).append("\"\n");
        return sb.toString();
    }

    /**
     * Minimal layers.idx rewrite (§5.2): explicit FILE entries that no longer
     * exist are dropped; DIR matchers are kept (they cover added/removed jars
     * beneath them); FILE/DIR ambiguity fails with {@code NJP-LAYERS-AMBIGUOUS}.
     *
     * @param exists predicate answering whether a path exists in the target
     */
    public static String rewriteLayersIndex(String oldLayersText,
            java.util.function.Predicate<String> exists) {
        StringBuilder sb = new StringBuilder();
        for (String raw : oldLayersText.lines().toList()) {
            String line = raw.stripTrailing();
            String trimmed = line.stripLeading();
            if (line.isBlank()) {
                sb.append(raw).append('\n');
                continue;
            }
            if (trimmed.startsWith("- \"") && trimmed.endsWith("\"")
                    && !trimmed.endsWith("\":")) {
                String p = SpringBootLayouts.unquote(
                        trimmed.substring(3, trimmed.length() - 1));
                if (!p.endsWith("/") && !exists.test(p))
                    continue; // drop stale explicit FILE matcher
            }
            sb.append(raw).append('\n');
        }
        return sb.toString();
    }

    /**
     * Reads the Maven coordinate of a jar file from its embedded
     * {@code META-INF/maven/.../pom.properties}; falls back to a
     * filename-based heuristic key when pom.properties is absent.
     */
    public static Coordinate coordinateOf(Path jarFile, String jarName) {
        try (ZipFile zf = new ZipFile(jarFile.toFile(), StandardCharsets.UTF_8)) {
            var e = zf.entries();
            while (e.hasMoreElements()) {
                ZipEntry ze = e.nextElement();
                if (ze.getName().startsWith("META-INF/maven/")
                        && ze.getName().endsWith("pom.properties")) {
                    Map<String, String> props = properties(zf.getInputStream(ze));
                    String group = props.get("groupId");
                    String artifact = props.get("artifactId");
                    String version = props.get("version");
                    if (group != null && artifact != null)
                        return new Coordinate(group, artifact,
                                classifier(jarName, artifact, version));
                }
            }
        } catch (IOException ignored) {
            // fall through to the filename heuristic
        }
        return new Coordinate("(no-coord)", jarName, "");
    }

    private static Map<String, String> properties(InputStream in) throws IOException {
        Map<String, String> out = new TreeMap<>();
        // pom.properties is small metadata: bounded read (§7.11)
        byte[] bytes = ArtifactPatchContainerReader
                .readBounded(in, 64 << 10, "pom.properties");
        for (String line : new String(bytes, StandardCharsets.UTF_8).split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0)
                out.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
        }
        return out;
    }

    /** Classifier heuristic: artifactId-version[-classifier].jar → classifier part. */
    static String classifier(String jarName, String artifactId, String version) {
        String base = jarName.endsWith(".jar") ? jarName.substring(0, jarName.length() - 4)
                : jarName;
        String prefix = artifactId + "-" + (version == null ? "" : version);
        if (base.equals(prefix))
            return "";
        if (base.startsWith(artifactId + "-") && version != null
                && base.startsWith(prefix))
            return base.substring(prefix.length() + 1);
        return "";
    }

    /** Extracts one entry of a jar into memory (used for nested reads). */
    public static byte[] readNested(Path jarFile, String entry) throws IOException {
        try (ZipFile zf = new ZipFile(jarFile.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry ze = zf.getEntry(entry);
            if (ze == null)
                throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                        "entry missing").param("path", entry);
            return ArtifactPatchContainerReader.readBounded(
                    zf, ze, 64 << 10);
        }
    }

    /** Reads a nested jar's coordinate from its bytes. */
    public static Coordinate coordinateOfBytes(byte[] jarBytes, String jarName) throws IOException {
        Path tmp = Files.createTempFile("njp-coord-", ".jar");
        try {
            Files.write(tmp, jarBytes);
            return coordinateOf(tmp, jarName);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
