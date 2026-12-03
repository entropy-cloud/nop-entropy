package io.nop.ib.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Shared crash-safe atomic file persistence for all {@code .nop-ib/} state files
 * (design 05 §8 / design 12 §2.1): creates parent directories, writes UTF-8 to a
 * unique sibling temp file, moves atomically onto {@code target} (with bounded
 * retry for transient Windows rename contention; falls back to
 * {@link StandardCopyOption#REPLACE_EXISTING} only on
 * {@link AtomicMoveNotSupportedException}), and cleans up any leftover temp file
 * on failure.
 */
public final class AtomicFiles {
    private static final int MAX_MOVE_ATTEMPTS = 4;

    private AtomicFiles() {
    }

    public static void writeString(Path target, String content) throws IOException {
        Path parent = target.toAbsolutePath().normalize().getParent();
        if (parent != null)
            Files.createDirectories(parent);
        String prefix = target.getFileName().toString() + ".";
        Path tmp = Files.createTempFile(parent, prefix, ".tmp");
        try {
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            IOException lastMoveError = null;
            for (int attempt = 0; attempt < MAX_MOVE_ATTEMPTS; attempt++) {
                try {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    return;
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                    return;
                } catch (IOException transientMoveError) {
                    lastMoveError = transientMoveError;
                    if (attempt + 1 < MAX_MOVE_ATTEMPTS) {
                        try {
                            Thread.sleep(10L * (attempt + 1));
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw transientMoveError;
                        }
                    }
                }
            }
            throw lastMoveError;
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // best-effort temp cleanup
            }
            throw e;
        }
    }
}
