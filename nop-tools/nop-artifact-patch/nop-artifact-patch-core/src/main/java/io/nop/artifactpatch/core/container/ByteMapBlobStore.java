package io.nop.artifactpatch.core.container;

import io.nop.artifactpatch.core.ArtifactPatchErrors;

import java.io.ByteArrayInputStream;

/**
 * In-memory blob store (tests / small legacy byte[] APIs only — never on
 * production container/payload paths, design §7.11).
 */
final class ByteMapBlobStore implements BlobStore {
    private final java.util.Map<String, byte[]> blobs;

    ByteMapBlobStore(java.util.Map<String, byte[]> blobs) {
        this.blobs = java.util.Map.copyOf(blobs);
    }

    @Override
    public boolean exists(String digest) {
        return blobs.containsKey(digest);
    }

    @Override
    public long size(String digest) {
        byte[] b = blobs.get(digest);
        if (b == null)
            throw missing(digest);
        return b.length;
    }

    @Override
    public java.io.InputStream openStream(String digest) {
        byte[] b = blobs.get(digest);
        if (b == null)
            throw missing(digest);
        return new ByteArrayInputStream(b);
    }

    @Override
    public java.util.Set<String> digests() {
        return blobs.keySet();
    }

    @Override
    public boolean verifyOnOpen() {
        return false; // bytes are the addressed values themselves
    }

    private static io.nop.artifactpatch.core.ArtifactPatchException missing(String digest) {
        return new io.nop.artifactpatch.core.ArtifactPatchException(
                ArtifactPatchErrors.BLOB_MISSING,
                "blob not present in store").param("blob", digest);
    }
}
