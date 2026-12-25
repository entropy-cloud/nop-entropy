package io.nop.artifactpatch.core.dir;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Writes a virtual file tree back to disk via a staging directory and atomic
 * swap (design Wave 8 WI53). Mirrors JarSplicer semantics at the directory level.
 */
public final class DirSplicer {
    /** One operation on the target tree. */
    public sealed interface DirOp permits Put, PutFile, Delete {
    }

    /** Create or replace a file with the given bytes. */
    public record Put(String relativePath, byte[] data) implements DirOp {
    }

    /**
     * Create or replace a file from an on-disk source (streaming copy, design
     * §7.11 — the file is never buffered whole). Emitted by {@link #diff}.
     */
    public record PutFile(String relativePath, java.nio.file.Path source)
            implements DirOp {
    }

    /** Delete a file (must exist). */
    public record Delete(String relativePath) implements DirOp {
    }

    /**
     * Applies ops to {@code baseDir}, producing {@code outputDir}. Does not
     * modify baseDir. The output is built in a sibling staging dir then moved
     * to the final path (atomic on the same volume).
     */
    public void splice(Path baseDir, List<DirOp> ops, Path outputDir) throws IOException {
        if (!Files.isDirectory(baseDir))
            throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                    "base is not a directory").param("path", baseDir.toString());
        if (Files.exists(outputDir))
            throw new ArtifactPatchException(ArtifactPatchErrors.OUTPUT_EXISTS,
                    "output directory already exists").param("path", outputDir.toString());

        // staging: full copy of base, then apply ops, then atomic move
        Path parent = outputDir.toAbsolutePath().getParent();
        Path staging = Files.createTempDirectory(parent, "njp-dir-");
        try {
            copyTree(baseDir, staging);
            applyOps(staging, ops);
            Files.move(staging, outputDir, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(staging, outputDir, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            deleteTree(staging);
            throw e;
        }
    }

    /** Applies ops in place to an existing directory (used by tests / in-place mode). */
    public void applyOps(Path dir, List<DirOp> ops) throws IOException {
        for (DirOp op : ops) {
            if (op instanceof Put put) {
                Path target = dir.resolve(put.relativePath());
                if (isOutside(dir, target))
                    throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                            "path escapes directory").param("path", put.relativePath());
                Files.createDirectories(target.getParent());
                Files.write(target, put.data());
            } else if (op instanceof PutFile put) {
                Path target = dir.resolve(put.relativePath());
                if (isOutside(dir, target))
                    throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                            "path escapes directory").param("path", put.relativePath());
                Files.createDirectories(target.getParent());
                try (java.io.OutputStream out = Files.newOutputStream(target)) {
                    Files.copy(put.source(), out);
                }
            } else if (op instanceof Delete del) {
                Path target = dir.resolve(del.relativePath());
                if (isOutside(dir, target))
                    throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                            "path escapes directory").param("path", del.relativePath());
                Files.deleteIfExists(target);
            }
        }
    }

    /** Computes ops that transform {@code baseDir} into {@code targetDir}. */
    public List<DirOp> diff(Path baseDir, Path targetDir) throws IOException {
        DirScanner scanner = new DirScanner();
        var base = scanner.scan(baseDir);
        var target = scanner.scan(targetDir);

        Map<String, DirScanner.DirEntry> baseMap = new LinkedHashMap<>();
        for (var e : base.entries()) baseMap.put(e.relativePath(), e);
        Map<String, DirScanner.DirEntry> targetMap = new LinkedHashMap<>();
        for (var e : target.entries()) targetMap.put(e.relativePath(), e);

        List<DirOp> ops = new java.util.ArrayList<>();
        // put: new or changed files
        for (var e : targetMap.entrySet()) {
            var b = baseMap.get(e.getKey());
            if (b == null || !b.sha256().equals(e.getValue().sha256()))
                ops.add(new PutFile(e.getKey(), targetDir.resolve(e.getKey())));
        }
        // delete: files in base but not in target
        for (var e : baseMap.entrySet()) {
            if (!targetMap.containsKey(e.getKey()))
                ops.add(new Delete(e.getKey()));
        }
        return ops;
    }

    private static boolean isOutside(Path root, Path p) {
        return !p.normalize().startsWith(root.normalize());
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> stream = Files.walk(from)) {
            for (Path p : stream.toList()) {
                Path rel = from.relativize(p);
                Path dst = to.resolve(rel);
                if (Files.isDirectory(p)) {
                    Files.createDirectories(dst);
                } else {
                    Files.createDirectories(dst.getParent());
                    Files.copy(p, dst, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void deleteTree(Path dir) {
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.sorted(java.util.Comparator.reverseOrder())
                    .forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) {} });
        } catch (IOException ignored) {
        }
    }
}
