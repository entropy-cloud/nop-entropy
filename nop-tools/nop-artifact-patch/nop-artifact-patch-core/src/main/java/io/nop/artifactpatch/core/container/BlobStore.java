package io.nop.artifactpatch.core.container;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.splice.JarSplicer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * Streaming blob accessor (design §7.11). A blob store answers by content
 * digest and never requires a whole payload in heap: consumers either copy
 * ({@link #copyTo}) or open a stream ({@link #openStream}, re-openable).
 * Read backends are backed by the patch container's {@code ZipFile} random
 * access (lazy SHA-256/size verification on first open); write backends
 * (create/merge) are backed by an on-disk content-addressed staging
 * directory (blobs live as files, never as {@code byte[]}).
 */
public interface BlobStore extends AutoCloseable {
    /** Whether the store carries the blob addressed by {@code digest}. */
    boolean exists(String digest);

    /** Declared/actual blob size in bytes (metadata; no payload read). */
    long size(String digest) throws IOException;

    /** Opens the blob payload; streams may be opened repeatedly. */
    InputStream openStream(String digest) throws IOException;

    /** Streams the blob payload into {@code out} without buffering it whole. */
    default void copyTo(String digest, OutputStream out) throws IOException {
        try (InputStream in = openStream(digest)) {
            in.transferTo(out);
        }
    }

    /** Digests carried by this store (insertion or manifest order). */
    Set<String> digests();

    /** True when the payload is digest/size-verified at first open. */
    boolean verifyOnOpen();

    /** Stream opener adapter for splice paths (design §7.11). */
    default JarSplicer.StreamOpener opener(String digest) {
        return () -> openStream(digest);
    }

    /** In-memory store for tests and small legacy byte[] APIs only. */
    static BlobStore of(Map<String, byte[]> blobs) {
        return new ByteMapBlobStore(blobs);
    }

    /**
     * Compatibility view: a lazily-loaded {@code Map<digest, bytes>}. Each
     * {@code get} loads exactly one blob (bounded by its declared size);
     * production hot paths use the streaming methods instead. Retained for
     * the legacy byte[] splice/signature APIs and tests.
     */
    static Map<String, byte[]> lazyMapView(BlobStore store) {
        return new AbstractMap<>() {
            @Override
            public byte[] get(Object key) {
                if (!(key instanceof String digest) || !store.exists(digest))
                    return null;
                try {
                    long cap = store.size(digest);
                    ByteArrayOutputStream out = new ByteArrayOutputStream(
                            (int) Math.min(cap, 1 << 20));
                    store.copyTo(digest, out);
                    if (out.size() != cap)
                        throw new ArtifactPatchException(ArtifactPatchErrors.BLOB_SIZE_MISMATCH,
                                "blob size differs from declared size").param("blob", digest);
                    return out.toByteArray();
                } catch (IOException e) {
                    throw new ArtifactPatchException(ArtifactPatchErrors.IO_FAILED,
                            "cannot read blob", e).param("blob", String.valueOf(key));
                }
            }

            @Override
            public boolean containsKey(Object key) {
                return key instanceof String s && store.exists(s);
            }

            @Override
            public int size() {
                return store.digests().size();
            }

            @Override
            public Set<Entry<String, byte[]>> entrySet() {
                return new AbstractSet<>() {
                    @Override
                    public Iterator<Entry<String, byte[]>> iterator() {
                        Iterator<String> it = store.digests().iterator();
                        return new Iterator<>() {
                            @Override
                            public boolean hasNext() {
                                return it.hasNext();
                            }

                            @Override
                            public Entry<String, byte[]> next() {
                                String d = it.next();
                                return Map.entry(d, get(d));
                            }
                        };
                    }

                    @Override
                    public int size() {
                        return store.digests().size();
                    }
                };
            }
        };
    }

    @Override
    default void close() throws IOException {
    }
}
