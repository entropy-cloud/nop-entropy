package io.nop.jarpatch.core.dir;

import io.nop.jarpatch.core.JarPatchErrors;
import io.nop.jarpatch.core.JarPatchException;
import io.nop.jarpatch.core.digest.LogicalDigester;
import io.nop.jarpatch.core.scanner.ContainerView;
import io.nop.jarpatch.core.scanner.JarScanner;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Walks a directory tree and produces an entry list aligned with the jar
 * ContainerView semantics (relative path → SHA-256), design Wave 8 WI52.
 * Symbolic links are rejected (fail-closed, same as jar nested intake).
 */
public final class DirScanner {
    /** One file entry in a directory tree. */
    public record DirEntry(String relativePath, long size, String sha256) {
    }

    /** Result of scanning a directory tree. */
    public record DirView(Path root, List<DirEntry> entries) {
    }

    /**
     * Scans {@code root} recursively (files only, relative '/'-separated paths,
     * sorted for deterministic identity).
     */
    public DirView scan(Path root) throws IOException {
        if (!Files.isDirectory(root))
            throw new JarPatchException(JarPatchErrors.SCHEMA_INVALID,
                    "root is not a directory").param("path", root.toString());

        List<DirEntry> entries = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile).forEach(p -> {
                if (Files.isSymbolicLink(p))
                    throw new JarPatchException(JarPatchErrors.LAYOUT_INVALID,
                            "symbolic link in directory tree").param("path", p.toString());
                String rel = root.relativize(p).toString().replace('\\', '/');
                try {
                    byte[] data = Files.readAllBytes(p);
                    entries.add(new DirEntry(rel, data.length, sha256Hex(data)));
                } catch (IOException e) {
                    throw new JarPatchException(JarPatchErrors.IO_FAILED,
                            "cannot read file").param("path", p.toString());
                }
            });
        }
        entries.sort((a, b) -> a.relativePath().compareTo(b.relativePath()));
        return new DirView(root, entries);
    }

    /** Reads one file from the tree by relative path. */
    public byte[] readFile(DirView view, String relativePath) throws IOException {
        Path p = view.root().resolve(relativePath);
        return Files.readAllBytes(p);
    }

    /**
     * Recursive identity scan (design §3.7, plan 2669 Phase 2): every regular
     * file becomes a FILE entry (entryLogical = entryRaw = sha256(bytes)); a
     * file whose content parses as a zip container becomes a NESTED entry
     * (entryLogical = containerLogical via JarScanner, entryRaw = sha256 of the
     * archive bytes). Content decides — names/suffixes are irrelevant (§3.3);
     * zip-magic content that fails to parse is rejected NJP-NESTED-INVALID.
     * Empty directories, timestamps, permission bits and owners never enter
     * the identity.
     */
    public List<DirLogicalDigester.DirIdEntry> scanIdentity(Path root) throws IOException {
        if (!Files.isDirectory(root))
            throw new JarPatchException(JarPatchErrors.SCHEMA_INVALID,
                    "root is not a directory").param("path", root.toString());

        List<DirLogicalDigester.DirIdEntry> entries = new ArrayList<>();
        Path controlDir = root.resolve(".nop-jar-patch").normalize();
        try (Stream<Path> stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile)
                    // the reserved control plane (.nop-jar-patch: lock/journal/
                    // backup/staging, §7.3) never enters dir identity
                    .filter(p -> !p.normalize().startsWith(controlDir))
                    .forEach(p -> {
                if (Files.isSymbolicLink(p))
                    throw new JarPatchException(JarPatchErrors.LAYOUT_INVALID,
                            "symbolic link in directory tree").param("path", p.toString());
                String rel = root.relativize(p).toString().replace('\\', '/');
                String raw = streamSha256(p);
                if (hasZipMagic(p)) {
                    ContainerView view = new JarScanner().scan(p); // NESTED_INVALID on corrupt
                    entries.add(new DirLogicalDigester.DirIdEntry(rel, true, raw,
                            LogicalDigester.containerLogical(view)));
                } else {
                    entries.add(new DirLogicalDigester.DirIdEntry(rel, false, raw, raw));
                }
            });
        }
        entries.sort(DirLogicalDigester.UTF8_ORDER);
        return entries;
    }

    private static String streamSha256(Path p) {
        MessageDigest md = LogicalDigester.sha256();
        try (InputStream in = Files.newInputStream(p)) {
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) != -1)
                md.update(buf, 0, r);
            return LogicalDigester.bytesToHex(md.digest());
        } catch (IOException e) {
            throw new JarPatchException(JarPatchErrors.IO_FAILED,
                    "cannot read file").param("path", p.toString());
        }
    }

    private static boolean hasZipMagic(Path p) {
        try (InputStream in = Files.newInputStream(p)) {
            byte[] head = in.readNBytes(4);
            if (head.length < 4 || head[0] != 'P' || head[1] != 'K')
                return false;
            return (head[2] == 3 && head[3] == 4) || (head[2] == 5 && head[3] == 6);
        } catch (IOException e) {
            throw new JarPatchException(JarPatchErrors.IO_FAILED,
                    "cannot read file").param("path", p.toString());
        }
    }

    static String sha256Hex(byte[] data) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder hex = new StringBuilder(d.length * 2);
            for (byte b : d) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new JarPatchException(JarPatchErrors.IO_FAILED,
                    "SHA-256 unavailable", e);
        }
    }
}
