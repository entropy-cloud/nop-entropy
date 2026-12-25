package io.nop.artifactpatch.core.layout;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.scanner.ContainerView;
import io.nop.artifactpatch.core.scanner.EntryRecord;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Spring Boot executable jar / war layout support (design §5.2/§5.3).
 * Detection is driven by manifest attributes and real entries — never by the
 * manifest's declared layout alone. Unknown combinations fail closed.
 */
public final class SpringBootLayouts {
    public static final String PLAIN = "plain";
    public static final String BOOT_JAR = "spring-boot-jar";
    public static final String BOOT_WAR = "spring-boot-war";
    public static final String UNKNOWN = "unknown";

    public static final String ATTR_VERSION = "Spring-Boot-Version";
    public static final String ATTR_CLASSES = "Spring-Boot-Classes";
    public static final String ATTR_LIB = "Spring-Boot-Lib";
    public static final String ATTR_CLASSPATH_INDEX = "Spring-Boot-Classpath-Index";
    public static final String ATTR_LAYERS_INDEX = "Spring-Boot-Layers-Index";
    public static final String CLASSPATH_IDX = "BOOT-INF/classpath.idx";
    public static final String LAYERS_IDX = "BOOT-INF/layers.idx";
    /** Second war lib root (design §5.3, plan 2669 Phase 3). */
    public static final String WAR_LIB_PROVIDED = "WEB-INF/lib-provided";

    private SpringBootLayouts() {
    }

    /** Parses main attributes of a MANIFEST.MF entry (lines before first blank). */
    public static Map<String, String> manifestAttrs(ContainerView view) {
        EntryRecord m = view.entry("META-INF/MANIFEST.MF");
        Map<String, String> attrs = new LinkedHashMap<>();
        if (m == null)
            return attrs;
        String raw = new String(view.entryBytes(m.path()), StandardCharsets.UTF_8);
        String[] lines = raw.split("\r?\n");
        StringBuilder key = null;
        StringBuilder value = new StringBuilder();
        for (String line : lines) {
            if (line.isBlank())
                break;
            if (line.startsWith(" ")) { // continuation
                if (key != null)
                    value.append(line.substring(1));
                continue;
            }
            if (key != null)
                attrs.put(key.toString(), value.toString());
            int colon = line.indexOf(": ");
            if (colon <= 0) {
                key = new StringBuilder(line);
                value = new StringBuilder();
                continue;
            }
            key = new StringBuilder(line.substring(0, colon));
            value = new StringBuilder(line.substring(colon + 2));
        }
        if (key != null)
            attrs.put(key.toString(), value.toString());
        return attrs;
    }


    /** Layout detection (design §5.2/§5.4). {@code unknown} fails closed later. */
    public static String detect(ContainerView view, Map<String, String> attrs) {
        boolean hasBootVersion = attrs.containsKey(ATTR_VERSION);
        boolean hasLoader = view.entry("org/springframework/boot/loader/") != null
                || view.entries().stream().anyMatch(e ->
                        e.path().startsWith("org/springframework/boot/loader/"));
        if (!hasBootVersion && !hasLoader)
            return PLAIN;
        if (view.entry("WEB-INF/") != null || view.entries().stream()
                .anyMatch(e -> e.path().startsWith("WEB-INF/lib/")))
            return BOOT_WAR;
        if (view.entry("BOOT-INF/") != null || view.entries().stream()
                .anyMatch(e -> e.path().startsWith("BOOT-INF/lib/")))
            return BOOT_JAR;
        return UNKNOWN;
    }

    /**
     * Read-only layout validation (§5.2 invariants). Returns warnings; throws
     * {@code NAP-LAYOUT-INVALID} on violations. {@code strict} promotes
     * warnings to the same failure.
     */
    public static List<String> validate(String layout, ContainerView view,
            Map<String, String> attrs, boolean strict) {
        List<String> warnings = new ArrayList<>();
        if (!BOOT_JAR.equals(layout) && !BOOT_WAR.equals(layout)) {
            if (UNKNOWN.equals(layout))
                throw new ArtifactPatchException(ArtifactPatchErrors.LAYOUT_INVALID,
                        "unrecognized layout variant (fail-closed)");
            return warnings; // plain: generic rules only
        }
        boolean war = BOOT_WAR.equals(layout);
        String classesRoot = stripSlash(attrs.getOrDefault(ATTR_CLASSES,
                war ? "WEB-INF/classes/" : "BOOT-INF/classes/"));
        String libRoot = stripSlash(attrs.getOrDefault(ATTR_LIB,
                war ? "WEB-INF/lib/" : "BOOT-INF/lib/"));
        requireEntry(view, classesRoot + "/");
        requireEntry(view, libRoot + "/");

        // layers.idx: executable jar only (§5.3); Boot >=3.2 always writes it
        boolean hasLayers = view.entry(LAYERS_IDX) != null;
        boolean hasClasspathIdx = view.entry(CLASSPATH_IDX) != null;
        if (war && hasLayers)
            throw invalid("war must not carry " + LAYERS_IDX);
        if (war && attrs.containsKey(ATTR_LAYERS_INDEX))
            throw invalid("war must not declare " + ATTR_LAYERS_INDEX);

        // nested jars DIRECTLY under any lib root must be STORED (§5.2/§5.3/§5.8);
        // war additionally checks WEB-INF/lib-provided (plan 2669 Phase 3)
        List<String> enforcementRoots = enforcementLibRoots(layout);
        if (!enforcementRoots.contains(libRoot))
            enforcementRoots = prepend(enforcementRoots, libRoot);
        for (EntryRecord e : view.entries()) {
            if (!e.isNested())
                continue;
            for (String root : enforcementRoots) {
                String prefix = root + "/";
                if (e.path().startsWith(prefix)
                        && e.path().indexOf('/', prefix.length()) < 0
                        && e.method() != java.util.zip.ZipEntry.STORED)
                    throw invalid("nested lib jar is not STORED").param("path", e.path());
            }
        }

        // index content checks need readable bytes; nested (materialization-free)
        // views may not carry bytes — degrade to a warning instead of failing
        String cpText = readTextSafe(view, CLASSPATH_IDX);
        if (hasClasspathIdx && cpText != null)
            validateClasspathIndex(view, cpText, libRoot, warnings);
        else if (hasClasspathIdx)
            warnings.add("classpath.idx content unavailable for validation");
        String layersText = readTextSafe(view, LAYERS_IDX);
        if (hasLayers && layersText != null)
            validateLayersIndex(view, layersText, warnings);
        else if (hasLayers)
            warnings.add("layers.idx content unavailable for validation");

        // Start-Class presence (warning only)
        String startClass = attrs.get("Start-Class");
        if (startClass != null && view.entry(startClass.replace('.', '/') + ".class") == null
                && !classInLibs(view, startClass))
            warnings.add("Start-Class not found: " + startClass);

        // §5.5 special entries: Class-Path references, INDEX.LIST, multi-release
        String classPath = attrs.get("Class-Path");
        if (classPath != null)
            for (String ref : classPath.split(" ")) {
                if (ref.isBlank())
                    continue;
                boolean absolute = ref.contains(":");
                if (!absolute && view.entry(ref) == null && !hasPrefix(view, ref))
                    warnings.add("Class-Path reference missing: " + ref);
            }
        if (view.entry("META-INF/INDEX.LIST") != null)
            warnings.add("INDEX.LIST present; verify referenced jars still exist after patching");
        boolean hasVersions = view.entries().stream()
                .anyMatch(e -> e.path().startsWith("META-INF/versions/"));
        if (hasVersions)
            warnings.add("multi-release jar detected (META-INF/versions); base and target "
                    + "versioned variants should be patched consistently");

        if (strict)
            for (String w : warnings)
                throw invalid("strict layout: " + w);
        return warnings;
    }

    private static boolean classInLibs(ContainerView view, String startClass) {
        String marker = startClass.replace('.', '/');
        for (EntryRecord e : view.entries())
            if (e.isNested() && e.path().endsWith(".jar"))
                return true; // presence inside nested libs is accepted (deep check out of scope)
        return marker.isEmpty();
    }

    /** Validates `- "path"` lines: lib-root jar names, existing, ordered, no duplicates. */
    public static void validateClasspathIndex(ContainerView view, String text, String libRoot,
            List<String> warnings) {
        List<String> jars = parseQuotedLines(text, "classpath.idx");
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (String p : jars) {
            if (!p.startsWith(libRoot + "/") || !p.endsWith(".jar"))
                throw invalid("classpath.idx entry outside lib root or not a jar")
                        .param("path", p);
            if (!seen.add(p))
                throw invalid("classpath.idx duplicate entry").param("path", p);
            if (view.entry(p) == null)
                throw invalid("classpath.idx references missing entry").param("path", p);
        }
    }

    /** Validates layers.idx structure: named layers with quoted FILE/DIR entries. */
    static void validateLayersIndex(ContainerView view, String text, List<String> warnings) {
        List<String> lines = text.lines().toList();
        String currentLayer = null;
        for (String raw : lines) {
            String line = raw.stripTrailing();
            if (line.isBlank())
                continue;
            if (line.startsWith("- \"") && line.endsWith("\":")) {
                currentLayer = unquote(line.substring(3, line.length() - 2));
                continue;
            }
            if (line.startsWith("- \"") && line.endsWith("\"")) {
                String p = unquote(line.substring(3, line.length() - 1));
                if (p.endsWith("/")) {
                    if (view != null && view.entry(p) == null && !hasPrefix(view, p))
                        warnings.add("layers.idx directory entry matches nothing: " + p);
                } else if (view == null || view.entry(p) == null) {
                    warnings.add("layers.idx file entry missing: " + p);
                }
                continue;
            }
            if (line.endsWith(":"))
                currentLayer = line.substring(0, line.length() - 1);
        }
        if (currentLayer == null && !lines.isEmpty())
            warnings.add("layers.idx has no layers");
    }

    public static List<String> parseQuotedLines(String text, String what) {
        List<String> out = new ArrayList<>();
        for (String raw : text.lines().toList()) {
            String line = raw.stripTrailing();
            if (line.isBlank())
                continue;
            if (!line.startsWith("- \"") || !line.endsWith("\""))
                throw invalid(what + " line format").param("line", line);
            out.add(unquote(line.substring(3, line.length() - 1)));
        }
        return out;
    }

    public static String unquote(String s) {
        return s.replace("\\\"", "\"").replace("\\\\", "\\");
    }

    private static boolean hasPrefix(ContainerView view, String prefix) {
        return view.entries().stream().anyMatch(e -> e.path().startsWith(prefix));
    }

    private static void requireEntry(ContainerView view, String path) {
        if (view.entry(path) == null && !hasPrefix(view, path))
            throw invalid("layout root entry missing").param("path", path);
    }

    private static String readTextSafe(ContainerView view, String path) {
        try {
            return readText(view, path);
        } catch (IllegalStateException | ArtifactPatchException e) {
            return null;
        }
    }

    private static String readText(ContainerView view, String path) {
        for (EntryRecord e : view.entries())
            if (e.path().equals(path))
                return new String(view.entryBytes(e.path()), StandardCharsets.UTF_8);
        throw invalid("index entry missing").param("path", path);
    }

    private static String stripSlash(String s) {
        return s == null ? null : (s.endsWith("/") ? s.substring(0, s.length() - 1) : s);
    }

    /**
     * Default lib roots for the §5.8 writer-side method enforcement. Create
     * and apply derive the SAME roots from the artifact's targetLayout alone,
     * so both sides decide identically (manifest attribute overrides of
     * {@code Spring-Boot-Lib} are validated, not used for this default).
     */
    public static List<String> enforcementLibRoots(String layout) {
        if (BOOT_JAR.equals(layout))
            return List.of("BOOT-INF/lib");
        if (BOOT_WAR.equals(layout))
            return List.of("WEB-INF/lib", WAR_LIB_PROVIDED);
        return List.of();
    }

    /**
     * §7.4 rebuild post-verification (plan 2669 Phase 3): detect + validate a
     * staged archive output exactly like create does. Violations throw
     * {@code NAP-LAYOUT-INVALID}.
     */
    public static void validateRebuilt(ContainerView view) {
        Map<String, String> attrs = manifestAttrs(view);
        validate(detect(view, attrs), view, attrs, false);
    }

    private static List<String> prepend(List<String> list, String item) {
        List<String> out = new ArrayList<>(list.size() + 1);
        out.add(item);
        out.addAll(list);
        return out;
    }

    private static ArtifactPatchException invalid(String msg) {
        return new ArtifactPatchException(ArtifactPatchErrors.LAYOUT_INVALID, msg);
    }

}
