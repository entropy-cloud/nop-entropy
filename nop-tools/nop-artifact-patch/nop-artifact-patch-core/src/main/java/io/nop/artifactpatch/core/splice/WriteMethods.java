package io.nop.artifactpatch.core.splice;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;

/**
 * Write-time compression method policy (design §5.8, plan 2669 Phase 3).
 *
 * <p>The v1 write-out carries no {@code method} field in the manifest (recorded
 * adjudication: the manifest {@code method} enum is read-side only, v2 write-out
 * lands with the Wave 10 rename). The writer therefore decides the method
 * itself with this single deterministic function, so the create-side
 * {@code target.raw} replay and the apply-side rebuild produce identical
 * bytes from identical inputs. Decision order:</p>
 *
 * <ol>
 *   <li><b>Layout enforcement</b> — a nested archive directly under a detected
 *       lib root ({@code BOOT-INF/lib} for executable jar; {@code WEB-INF/lib}
 *       and {@code WEB-INF/lib-provided} for war) is written STORED in every
 *       op form (add/replace/nested). This constrains only the outer container
 *       entry that carries the lib jar, never entries inside it.</li>
 *   <li><b>nested</b> — the recorded {@code stored} flag wins (create encodes
 *       the parent-level target entry's actual method there: §5.8 "target
 *       entry actual method takes precedence"). No flag → base slot method.</li>
 *   <li><b>replace</b> — base slot method (v1 derivation, §5.8); a recorded
 *       {@code stored} flag (--stored forcing) overrides.</li>
 *   <li><b>add defaults</b> — DEFLATED, except entries already carrying
 *       compressed data: any NESTED-identified entry (zip content) and the
 *       §5.8 media/archive extensions default to STORED, or a recorded
 *       {@code stored} flag (--stored forcing).</li>
 * </ol>
 */
public final class WriteMethods {
    /** "Already compressed" media/archive extensions (§5.8 default table). */
    public static final Set<String> ALREADY_COMPRESSED_EXTENSIONS = Set.of(
            ".png", ".jpg", ".jpeg", ".gif", ".webp", ".gz", ".tgz", ".bz2", ".xz",
            ".zst", ".7z", ".mp3", ".mp4", ".ogg", ".woff", ".woff2");

    private WriteMethods() {
    }

    /**
     * Decides the write method of one changed/added entry. Unchanged entries
     * never reach this function — they are copied byte-for-byte with their
     * original method (design §7.4 splice profile).
     *
     * @param opKind         "add", "replace" or "nested"
     * @param path           entry path in the outer container
     * @param baseMethod     method of the base slot ({@code DEFLATED} for adds)
     * @param nestedOpStored recorded op decision (nested: create encodes the
     *                       parent-level target entry's actual method; add/
     *                       replace: the --stored forcing)
     * @param zipContent     true when the written bytes are a parsable zip
     *                       container (NESTED-identified add/replace payload)
     * @param libRoots       enforcement lib roots of the artifact being written
     */
    public static int decideMethod(String opKind, String path, int baseMethod,
            boolean nestedOpStored, boolean zipContent, List<String> libRoots) {
        boolean nestedArchive = "nested".equals(opKind) || zipContent;
        // (1) §5.8 framework table: lib-root nested archives are STORED in all
        // op forms; the constraint applies only to the outer container entry
        if (nestedArchive && directlyUnderLibRoot(path, libRoots))
            return ZipEntry.STORED;
        return switch (opKind) {
            case "nested" -> nestedOpStored ? ZipEntry.STORED : baseMethod;
            case "replace" -> nestedOpStored ? ZipEntry.STORED : baseMethod;
            case "add" -> (nestedOpStored || zipContent || isAlreadyCompressed(path))
                    ? ZipEntry.STORED : ZipEntry.DEFLATED;
            default -> throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                    "no write-time method decision for op kind").param("op", opKind)
                    .param("path", path);
        };
    }

    /** True when the entry path carries an "already compressed" extension. */
    public static boolean isAlreadyCompressed(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        for (String ext : ALREADY_COMPRESSED_EXTENSIONS)
            if (lower.endsWith(ext))
                return true;
        return false;
    }

    /** True when {@code path} is a DIRECT child of one of the lib roots. */
    public static boolean directlyUnderLibRoot(String path, List<String> libRoots) {
        if (libRoots == null)
            return false;
        for (String root : libRoots) {
            String prefix = root.endsWith("/") ? root : root + "/";
            if (path.startsWith(prefix) && path.indexOf('/', prefix.length()) < 0)
                return true;
        }
        return false;
    }
}
