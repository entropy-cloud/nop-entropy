package io.nop.artifactpatch.core.applier;

import io.nop.artifactpatch.core.ArtifactPatchErrors;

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
    public static final String CONTROL_DIR = ".nop-artifact-patch";
    public static final String[] SIDECAR_SUFFIXES = {".sha256", ".sha1", ".md5"};

    private OwnershipTable() {
    }

    /**
     * Validates ownership for one destination root. {@code artifactPaths} are
     * the normalized final output paths (relative to {@code root}); conflicts
     * throw {@code NAP-PATH-COLLISION} / {@code NAP-PATH-RESERVED} /
     * {@code NAP-PATH-OWNERSHIP-CONFLICT} and no lock/journal is created.
     */
    public static void validate(Path root, List<String> artifactPaths) {
        Set<String> exact = new HashSet<>();
        Set<String> folded = new HashSet<>();
        for (String p : artifactPaths) {
            String normalized = normalize(p);
            checkNotReserved(normalized);
            if (!exact.add(normalized))
                throw new ArtifactPatchCollision("duplicate artifact path", normalized);
            if (!folded.add(fold(normalized)))
                throw new ArtifactPatchCollision("case-folding artifact path collision", normalized);
            for (String suf : SIDECAR_SUFFIXES) {
                if (normalized.endsWith(suf) && exact.contains(
                        normalized.substring(0, normalized.length() - suf.length())))
                    throw new ArtifactPatchOwnership("artifact path collides with another "
                            + "artifact's sidecar", normalized);
            }
        }
        for (String p : exact)
            for (String suf : SIDECAR_SUFFIXES) {
                String derived = p + suf;
                if (exact.contains(derived))
                    throw new ArtifactPatchOwnership("artifact declares a path owned by "
                            + "another artifact's sidecar space", derived);
            }
        // control plane path reserved check (no directory creation here —
        // FileLockGuard.acquire does that; dry-run skips lock acquisition)
    }

    private static void ensureCreatable(Path root, String control) {
        try {
            Path dir = root.resolve(control);
            Files.createDirectories(dir);
        } catch (java.io.IOException e) {
            throw new ArtifactPatchOwnership("control plane directory not creatable",
                    control);
        }
    }

    static String normalize(String p) {
        return p.replace('\\', '/');
    }

    static void checkNotReserved(String p) {
        String first = p.split("/", 2)[0];
        if (first.equals(CONTROL_DIR))
            throw new ArtifactPatchReserved(p);
        String lower = fold(p);
        if (lower.equals(CONTROL_DIR) || lower.startsWith(CONTROL_DIR + "/")
                || lower.equals(CONTROL_DIR + "/apply.lock")
                || lower.startsWith(CONTROL_DIR + "/journal-")
                || lower.startsWith(CONTROL_DIR + "/backup/")
                || lower.startsWith(CONTROL_DIR + "/staging/"))
            throw new ArtifactPatchReserved(p);
    }

    static String fold(String p) {
        return normalize(p).toLowerCase(Locale.ROOT);
    }

    static final class ArtifactPatchCollision extends ArtifactPatchAbstract {
        ArtifactPatchCollision(String msg, String path) {
            super(ArtifactPatchErrors.PATH_COLLISION, msg, path);
        }
    }

    static final class ArtifactPatchReserved extends ArtifactPatchAbstract {
        ArtifactPatchReserved(String path) {
            super(ArtifactPatchErrors.PATH_RESERVED, "path enters the reserved control plane", path);
        }
    }

    static final class ArtifactPatchOwnership extends ArtifactPatchAbstract {
        ArtifactPatchOwnership(String msg, String path) {
            super(ArtifactPatchErrors.PATH_OWNERSHIP_CONFLICT, msg, path);
        }
    }

    static abstract class ArtifactPatchAbstract extends io.nop.artifactpatch.core.ArtifactPatchException {
        ArtifactPatchAbstract(String code, String msg, String path) {
            super(code, msg, java.util.Map.of("path", path));
        }
    }
}
