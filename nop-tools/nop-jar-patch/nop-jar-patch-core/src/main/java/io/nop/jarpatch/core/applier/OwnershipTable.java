package io.nop.jarpatch.core.applier;

import io.nop.jarpatch.core.JarPatchErrors;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pre-lock path ownership table (design §7.3): every managed final path —
 * artifact outputs, derived sidecars, and the reserved control plane — must be
 * pairwise distinct (exact and case-folded) before the lock is taken. Any
 * conflict fails without creating a single file.
 */
public final class OwnershipTable {
    public static final String CONTROL_DIR = ".nop-jar-patch";
    public static final String[] SIDECAR_SUFFIXES = {".sha256", ".sha1", ".md5"};

    private OwnershipTable() {
    }

    /**
     * Validates ownership for one destination root. {@code artifactPaths} are
     * the normalized final output paths (relative to {@code root}); conflicts
     * throw {@code NJP-PATH-COLLISION} / {@code NJP-PATH-RESERVED} /
     * {@code NJP-PATH-OWNERSHIP-CONFLICT} and no lock/journal is created.
     */
    public static void validate(Path root, List<String> artifactPaths) {
        Set<String> exact = new HashSet<>();
        Set<String> folded = new HashSet<>();
        for (String p : artifactPaths) {
            String normalized = normalize(p);
            checkNotReserved(normalized);
            if (!exact.add(normalized))
                throw new JarPatchCollision("duplicate artifact path", normalized);
            if (!folded.add(fold(normalized)))
                throw new JarPatchCollision("case-folding artifact path collision", normalized);
            for (String suf : SIDECAR_SUFFIXES) {
                if (normalized.endsWith(suf) && exact.contains(
                        normalized.substring(0, normalized.length() - suf.length())))
                    throw new JarPatchOwnership("artifact path collides with another "
                            + "artifact's sidecar", normalized);
            }
        }
        for (String p : exact)
            for (String suf : SIDECAR_SUFFIXES) {
                String derived = p + suf;
                if (exact.contains(derived))
                    throw new JarPatchOwnership("artifact declares a path owned by "
                            + "another artifact's sidecar space", derived);
            }
        // control plane must not be claimed by artifacts and must be creatable
        String control = CONTROL_DIR;
        for (String p : exact)
            if (p.equals(control) || p.startsWith(control + "/"))
                throw new JarPatchReserved(p);
        ensureCreatable(root, control);
    }

    private static void ensureCreatable(Path root, String control) {
        try {
            Path dir = root.resolve(control);
            Files.createDirectories(dir);
        } catch (java.io.IOException e) {
            throw new JarPatchOwnership("control plane directory not creatable",
                    control);
        }
    }

    static String normalize(String p) {
        return p.replace('\\', '/');
    }

    static void checkNotReserved(String p) {
        String first = p.split("/", 2)[0];
        if (first.equals(CONTROL_DIR))
            throw new JarPatchReserved(p);
        String lower = fold(p);
        if (lower.equals(CONTROL_DIR) || lower.startsWith(CONTROL_DIR + "/")
                || lower.equals(CONTROL_DIR + "/apply.lock")
                || lower.startsWith(CONTROL_DIR + "/journal-")
                || lower.startsWith(CONTROL_DIR + "/backup/")
                || lower.startsWith(CONTROL_DIR + "/staging/"))
            throw new JarPatchReserved(p);
    }

    static String fold(String p) {
        return normalize(p).toLowerCase(Locale.ROOT);
    }

    static final class JarPatchCollision extends JarPatchAbstract {
        JarPatchCollision(String msg, String path) {
            super(JarPatchErrors.PATH_COLLISION, msg, path);
        }
    }

    static final class JarPatchReserved extends JarPatchAbstract {
        JarPatchReserved(String path) {
            super(JarPatchErrors.PATH_RESERVED, "path enters the reserved control plane", path);
        }
    }

    static final class JarPatchOwnership extends JarPatchAbstract {
        JarPatchOwnership(String msg, String path) {
            super(JarPatchErrors.PATH_OWNERSHIP_CONFLICT, msg, path);
        }
    }

    static abstract class JarPatchAbstract extends io.nop.jarpatch.core.JarPatchException {
        JarPatchAbstract(String code, String msg, String path) {
            super(code, msg, java.util.Map.of("path", path));
        }
    }
}
