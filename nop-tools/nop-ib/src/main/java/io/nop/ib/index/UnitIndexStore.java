package io.nop.ib.index;

import io.nop.ib.NopIbException;
import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;
import io.nop.ib.util.AtomicFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * Persists unit indexes at {@code .nop-ib/units/<module>.bin} (versioned JSON
 * payload; see {@link UnitIndex} format note).
 */
public final class UnitIndexStore {
    public static final String STATE_DIR = ".nop-ib";

    private final Path repoRoot;

    public UnitIndexStore(Path repoRoot) {
        this.repoRoot = repoRoot;
    }

    private Path fileFor(String moduleArtifactId) {
        return repoRoot.resolve(STATE_DIR).resolve("units")
                .resolve(moduleArtifactId + ".bin");
    }

    public boolean exists(String moduleArtifactId) {
        return Files.isRegularFile(fileFor(moduleArtifactId));
    }

    public void save(UnitIndex index) {
        Path file = fileFor(index.getModuleArtifactId());
        // atomic temp+move with one retry: a long refresh can transiently fail
        // here (fd pressure during a 461-module scan) and the failure used to
        // abort the whole refresh AFTER the model was saved
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                AtomicFiles.writeString(file, sanitize(JsonOut.write(index.toMap())));
                return;
            } catch (IOException e) {
                last = e;
                try {
                    Thread.sleep(200);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        // cause message inline: the job log renders only the exception message,
        // so "Too many open files" etc. must be visible without the cause chain
        throw new NopIbException("failed to write unit index " + file + ": " + last, last);
    }

    /**
     * Replaces unpaired UTF-16 surrogates (2026-11-22: a full-module scan's
     * class-file constant pool strings can decode malformed modified-UTF-8 to
     * lone surrogates) — the UTF-8 encoder throws UnmappableCharacterException
     * on them and the whole index write (and thus the build) aborted. Sanitized
     * chars never affect correctness: change detection uses contentHash and
     * abiDigest computed at scan time, not this serialized form.
     */
    static String sanitize(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isSurrogate(c))
                continue;
            boolean prevHigh = i > 0 && Character.isHighSurrogate(s.charAt(i - 1));
            boolean nextLow = i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1));
            boolean paired = (Character.isHighSurrogate(c) && nextLow)
                    || (Character.isLowSurrogate(c) && prevHigh);
            if (!paired) {
                StringBuilder sb = new StringBuilder(s.length());
                for (int j = 0; j < s.length(); j++) {
                    char d = s.charAt(j);
                    if (Character.isHighSurrogate(d) && j + 1 < s.length()
                            && Character.isLowSurrogate(s.charAt(j + 1))) {
                        sb.append(d).append(s.charAt(++j));
                    } else if (Character.isSurrogate(d)) {
                        sb.append('?'); // unpaired surrogate: replace, never abort the write
                    } else {
                        sb.append(d);
                    }
                }
                return sb.toString();
            }
        }
        return s;
    }

    /** wave 11 clean: drop a module's persisted index (missing file = no-op). */
    public void delete(String moduleArtifactId) {
        try {
            Files.deleteIfExists(fileFor(moduleArtifactId));
        } catch (java.io.IOException e) {
            throw new io.nop.ib.NopIbException(
                    "cannot delete unit index for " + moduleArtifactId, e);
        }
    }

    public UnitIndex load(String moduleArtifactId) {
        Path file = fileFor(moduleArtifactId);
        if (!Files.isRegularFile(file))
            throw new NopIbException("unit index missing: " + file);
        try {
            UnitIndex index = UnitIndex.fromMap(JsonIn.asMapOrEmpty(JsonIn.parse(
                    Files.readString(file, StandardCharsets.UTF_8))));
            if (!UnitIndex.FORMAT_VERSION.equals(index.getFormatVersion()))
                throw new NopIbException("unit index format mismatch in " + file
                        + ": " + index.getFormatVersion());
            return index;
        } catch (IOException e) {
            throw new NopIbException("failed to read unit index " + file, e);
        }
    }

    /**
     * Loads a module's unit index when present and format-compatible; returns
     * {@code null} when missing or when an older/corrupt format version is
     * encountered (emitting an explicit warning so callers widen conservatively
     * and trigger re-indexing rather than silently reading an incompatible schema).
     */
    public UnitIndex loadOrNullOnFormatMismatch(String moduleArtifactId) {
        Path file = fileFor(moduleArtifactId);
        if (!Files.isRegularFile(file))
            return null;
        try {
            UnitIndex index = UnitIndex.fromMap(JsonIn.asMapOrEmpty(JsonIn.parse(
                    Files.readString(file, StandardCharsets.UTF_8))));
            if (!UnitIndex.FORMAT_VERSION.equals(index.getFormatVersion())) {
                System.err.println("[nop-ib] warn: unit index format mismatch for " + moduleArtifactId
                        + " (found=" + index.getFormatVersion() + ", expected="
                        + UnitIndex.FORMAT_VERSION + "); treating as missing");
                return null;
            }
            return index;
        } catch (IOException | RuntimeException e) {
            System.err.println("[nop-ib] warn: failed to read unit index for " + moduleArtifactId
                    + " (" + e + "); treating as missing");
            return null;
        }
    }

    public long cacheSizeBytes() {
        Path units = repoRoot.resolve(STATE_DIR).resolve("units");
        if (!Files.isDirectory(units))
            return 0;
        try (Stream<Path> stream = Files.walk(units)) {
            return stream.filter(Files::isRegularFile)
                    .mapToLong(p -> {
                        try {
                            return Files.size(p);
                        } catch (IOException e) {
                            return 0L;
                        }
                    }).sum();
        } catch (IOException e) {
            return 0;
        }
    }
}
