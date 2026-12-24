package io.nop.jarpatch.core.dir;

import io.nop.jarpatch.core.JarPatchErrors;
import io.nop.jarpatch.core.JarPatchException;

import java.io.IOException;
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
