package io.nop.artifactpatch.core.applier;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Destination exclusive lock (design §7.3-8): {@code <dest>/.nop-artifact-patch/
 * apply.lock} held via FileChannel lock for the whole transaction. Lock
 * conflict → exit-code 4 mapping via {@code NAP-DEST-LOCKED}.
 */
public final class FileLockGuard implements AutoCloseable {
    private final FileChannel channel;
    private final FileLock lock;
    private final Path lockFile;

    private FileLockGuard(FileChannel channel, FileLock lock, Path lockFile) {
        this.channel = channel;
        this.lock = lock;
        this.lockFile = lockFile;
    }

    /** Acquires the exclusive destination lock, creating the control dir. */
    public static FileLockGuard acquire(Path destRoot) throws IOException {
        Path controlDir = destRoot.resolve(OwnershipTable.CONTROL_DIR);
        Files.createDirectories(controlDir); // directory created here, not in dry-run
        Path lockFile = controlDir.resolve("apply.lock");
        FileChannel ch = FileChannel.open(lockFile,
                StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        FileLock lock = ch.tryLock();
        if (lock == null) {
            ch.close();
            throw new ArtifactPatchException(ArtifactPatchErrors.DEST_LOCKED,
                    "destination is locked by another apply").param("path", lockFile.toString());
        }
        return new FileLockGuard(ch, lock, lockFile);
    }

    public Path lockFile() {
        return lockFile;
    }

    @Override
    public void close() {
        try {
            if (lock != null)
                lock.release();
        } catch (IOException ignored) {
            // release failure does not mask the caller's outcome
        }
        try {
            channel.close();
        } catch (IOException ignored) {
            // same
        }
    }
}
