package io.nop.artifactpatch.core.scanner;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.Limits;
import io.nop.artifactpatch.core.digest.LogicalDigester;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reads any zip/jar into a normalized {@link ContainerView} (design §6.2):
 * central-directory enumeration, path/UTF-8/duplicate rejection, counted
 * streams against §8.4 limits, and unconditional nested recursion — identity
 * is intrinsic, no option influences it.
 */
public final class JarScanner {
    private long totalUncompressedBudget;

    public JarScanner() {
        this.totalUncompressedBudget = Limits.MAX_TOTAL_UNCOMPRESSED;
    }

    /** Lowers the total-uncompressed budget (lowering is allowed, raising is not). */
    public JarScanner withTotalUncompressedBudget(long cap) {
        if (cap > Limits.MAX_TOTAL_UNCOMPRESSED)
            throw new ArtifactPatchException(ArtifactPatchErrors.LIMIT_TOTAL_SIZE,
                    "budget raise above default requires explicit implementation support");
        this.totalUncompressedBudget = cap;
        return this;
    }

    public ContainerView scan(Path file) {
        try (ZipFile zip = new ZipFile(file.toFile(), ZipFile.OPEN_READ, StandardCharsets.UTF_8)) {
            String fileRaw = digestWholeFile(file);
            return scanZip(zip, 0, fileRaw, file);
        } catch (IOException e) {
            throw new ArtifactPatchException(ArtifactPatchErrors.NESTED_INVALID,
                    "cannot read container: " + file, e);
        }
    }

    private ContainerView scanZip(ZipFile zip, int depth, String fileRaw, Path source) throws IOException {
        List<EntryRecord> records = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        long uncompressedTotal = 0;
        int count = 0;

        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry ze = entries.nextElement();
            if (++count > Limits.MAX_ENTRIES)
                throw new ArtifactPatchException(ArtifactPatchErrors.LIMIT_ENTRY_COUNT,
                        "container entry count over budget")
                        .param("limit", Limits.MAX_ENTRIES);
            String name = ze.getName();
            if (!seen.add(name))
                throw new ArtifactPatchException(ArtifactPatchErrors.ENTRY_DUPLICATE,
                        "duplicate entry name").param("path", name);
            checkName(name, ze.isDirectory());
            if (ze.isDirectory())
                continue; // logical model ignores directories (design §3.3)

            // §5.8 intake: only STORED(0) and DEFLATED(8) are supported; any
            // other method (e.g. encrypted/AES vendor methods) fails closed
            int method = ze.getMethod();
            if (method != ZipEntry.STORED && method != ZipEntry.DEFLATED)
                throw new ArtifactPatchException(ArtifactPatchErrors.LAYOUT_INVALID,
                        "entry compression method is neither STORED nor DEFLATED")
                        .param("path", name).param("method", method);

            DigestResult res = countAndDigest(zip, ze);
            uncompressedTotal += res.uncompressed;
            if (uncompressedTotal > totalUncompressedBudget)
                throw new ArtifactPatchException(ArtifactPatchErrors.LIMIT_TOTAL_SIZE,
                        "container total uncompressed size over budget")
                        .param("limit", totalUncompressedBudget);

            // design §3.3: nesting is decided by content, not by name. Any entry
            // whose bytes start with a zip magic (PK\x03\x04 / empty PK\x05\x06)
            // and whose central directory parses is NESTED, whatever its name;
            // an archive-suffixed entry without zip magic is rejected.
            String logical = res.rawSha256;
            boolean archiveSuffix = name.endsWith(".jar") || name.endsWith(".war")
                    || name.endsWith(".zip") || name.endsWith(".ear")
                    || name.endsWith(".jmod");
            boolean zipMagic = res.hasZipMagic();
            if (archiveSuffix && !zipMagic)
                throw new ArtifactPatchException(ArtifactPatchErrors.NESTED_INVALID,
                        "archive-suffixed entry is not a parsable zip container")
                        .param("path", name);
            boolean nested = zipMagic;
            if (nested) {
                if (depth >= Limits.MAX_DEPTH)
                    throw new ArtifactPatchException(ArtifactPatchErrors.LIMIT_DEPTH,
                            "nesting depth over budget")
                            .param("depth", depth + 1).param("limit", Limits.MAX_DEPTH)
                            .param("path", name);
                logical = scanNested(zip, ze, depth, name);
            }
            records.add(new EntryRecord(name, nested, res.rawSha256, logical,
                    res.uncompressed, ze.getCompressedSize(), ze.getMethod()));
        }
        return new ContainerView(records, fileRaw, uncompressedTotal, source);
    }

    private record DigestResult(String rawSha256, long uncompressed, byte[] first4) {
        boolean hasZipMagic() {
            if (first4 == null || first4[0] != 'P' || first4[1] != 'K')
                return false;
            return (first4[2] == 3 && first4[3] == 4) // PK\x03\x04
                    || (first4[2] == 5 && first4[3] == 6); // PK\x05\x06 (empty zip)
        }
    }

    /**
     * Counted read + SHA-256 of the entry's uncompressed bytes. Never trusts
     * header sizes; enforces per-entry size and compression-ratio limits.
     */
    private DigestResult countAndDigest(ZipFile zip, ZipEntry ze) throws IOException {
        MessageDigest md = LogicalDigester.sha256();
        long uncompressed = 0;
        byte[] first4 = new byte[4];
        int first4Seen = 0;
        try (InputStream in = zip.getInputStream(ze)) {
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) != -1) {
                uncompressed += r;
                if (uncompressed > Limits.MAX_ENTRY_UNCOMPRESSED)
                    throw new ArtifactPatchException(ArtifactPatchErrors.LIMIT_ENTRY_SIZE,
                            "single entry uncompressed size over budget")
                            .param("path", ze.getName()).param("limit", Limits.MAX_ENTRY_UNCOMPRESSED);
                md.update(buf, 0, r);
                if (first4Seen < 4) {
                    int take = Math.min(r, 4 - first4Seen);
                    for (int i = 0; i < take; i++)
                        first4[first4Seen + i] = buf[i];
                    first4Seen += take;
                }
            }
        }
        long compressed = ze.getCompressedSize();
        if (compressed > 0 && uncompressed / compressed > Limits.MAX_COMPRESSION_RATIO
                && uncompressed > (1 << 20))
            throw new ArtifactPatchException(ArtifactPatchErrors.LIMIT_RATIO,
                    "compression ratio over budget")
                    .param("path", ze.getName())
                    .param("ratio", uncompressed / compressed)
                    .param("limit", Limits.MAX_COMPRESSION_RATIO);
        return new DigestResult(LogicalDigester.bytesToHex(md.digest()), uncompressed, first4);
    }

    /** Extracts the nested container to a temp file, scans it, cleans up. */
    private String scanNested(ZipFile zip, ZipEntry ze, int depth, String name) throws IOException {
        Path tmp = Files.createTempFile("nop-artifact-patch-nested-", ".jar");
        try {
            try (InputStream in = zip.getInputStream(ze)) {
                Files.copy(in, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            try (ZipFile child = new ZipFile(tmp.toFile(), ZipFile.OPEN_READ, StandardCharsets.UTF_8)) {
                ContainerView childView = scanZip(child, depth + 1, "", null);
                return LogicalDigester.containerLogical(childView);
            } catch (IOException e) {
                throw new ArtifactPatchException(ArtifactPatchErrors.NESTED_INVALID,
                        "nested container cannot be parsed")
                        .param("path", name).param("cause", e.toString());
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Whole-file SHA-256 for the top-level scan target (fileRaw, design §3.1). */
    private String digestWholeFile(Path file) throws IOException {
        MessageDigest md = LogicalDigester.sha256();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) != -1)
                md.update(buf, 0, r);
        }
        return LogicalDigester.bytesToHex(md.digest());
    }

    /** Name rules (design §3.3): NUL, backslash, leading '/', '.'/'..' segments, trailing '/'. */
    private void checkName(String name, boolean isDirectory) {
        if (name.indexOf('\0') >= 0 || name.indexOf('\\') >= 0)
            throw unsafe(name);
        if (name.startsWith("/"))
            throw unsafe(name);
        if (!isDirectory && name.endsWith("/"))
            throw unsafe(name);
        if (name.getBytes(StandardCharsets.UTF_8).length > Limits.MAX_PATH_BYTES)
            throw new ArtifactPatchException(ArtifactPatchErrors.LIMIT_PATH, "entry path over budget")
                    .param("limit", Limits.MAX_PATH_BYTES);
        String normalized = isDirectory ? name.substring(0, name.length() - 1) : name;
        for (String seg : normalized.split("/")) {
            if (seg.isEmpty())
                throw unsafe(name);
            if (".".equals(seg) || "..".equals(seg))
                throw unsafe(name);
            for (int i = 0; i < seg.length(); i++) {
                char c = seg.charAt(i);
                if (Character.isSurrogate(c) || c == '\uFFFD')
                    throw new ArtifactPatchException(ArtifactPatchErrors.ENTRY_NAME_INVALID,
                            "entry name is not valid UTF-8 scalar text").param("path", name);
            }
        }
    }

    private static ArtifactPatchException unsafe(String name) {
        return new ArtifactPatchException(ArtifactPatchErrors.ENTRY_PATH_UNSAFE, "unsafe entry path")
                .param("path", name);
    }
}
