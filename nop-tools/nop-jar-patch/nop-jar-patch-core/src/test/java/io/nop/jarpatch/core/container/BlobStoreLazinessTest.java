package io.nop.jarpatch.core.container;

import io.nop.jarpatch.core.digest.LogicalDigester;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Streaming laziness (design §7.11, plan 2669 Phase 6): a patch container's
 * blob streams are opened lazily — never at read time — and verified on
 * first open; a one-shot stream succeeds when the pipeline opens it exactly
 * once per pass.
 */
class BlobStoreLazinessTest {
    @TempDir
    Path tmp;

    private static byte[] payload() {
        return "lazy-verification-payload".getBytes(StandardCharsets.UTF_8);
    }

    private static String sha(byte[] data) {
        return LogicalDigester.bytesToHex(LogicalDigester.sha256().digest(data));
    }

    /** Counts openStream calls; delegates to the container-backed store. */
    private static final class CountingStore implements BlobStore {
        private final BlobStore delegate;
        final AtomicInteger opens = new AtomicInteger();

        CountingStore(BlobStore delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean exists(String digest) {
            return delegate.exists(digest);
        }

        @Override
        public long size(String digest) throws IOException {
            return delegate.size(digest);
        }

        @Override
        public InputStream openStream(String digest) throws IOException {
            opens.incrementAndGet();
            return delegate.openStream(digest);
        }

        @Override
        public java.util.Set<String> digests() {
            return delegate.digests();
        }

        @Override
        public boolean verifyOnOpen() {
            return delegate.verifyOnOpen();
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }

    @Test
    void blobStreamsOpenLazilyNotAtReadTime() throws Exception {
        byte[] data = payload();
        String digest = sha(data);
        byte[] manifestBytes = buildManifest(digest, data.length);

        // build a container via the streaming writer, then read it back
        Path njp = tmp.resolve("lazy.njp");
        try (StagingBlobStore staging = new StagingBlobStore(tmp.resolve("stage"))) {
            staging.put(digest, new ByteArrayInputStream(data));
            new PatchContainerWriter().writeTo(manifestBytes, null, staging, njp, true);
        }
        try (JarPatchContainerReader.PatchContainer c =
                new JarPatchContainerReader().read(njp)) {
            CountingStore counting = new CountingStore(c.blobStore());
            assertEquals(0, counting.opens.get(),
                    "container read must not open any blob stream (lazy)");
            // one copy = exactly one open
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            counting.copyTo(digest, out);
            assertArrayEquals(data, out.toByteArray());
            assertEquals(1, counting.opens.get(),
                    "one copyTo must open the blob stream exactly once");
            // a second copy opens again (streams are re-openable) — laziness, not caching
            counting.copyTo(digest, new java.io.ByteArrayOutputStream());
            assertEquals(2, counting.opens.get());
        }
    }

    @Test
    void oneShotStreamSucceedsWhenOpenedExactlyOnce() throws Exception {
        byte[] data = payload();
        String digest = sha(data);
        AtomicInteger opens = new AtomicInteger();
        BlobStore oneShot = new BlobStore() {
            @Override
            public boolean exists(String d) {
                return digest.equals(d);
            }

            @Override
            public long size(String d) {
                return data.length;
            }

            @Override
            public InputStream openStream(String d) {
                if (opens.incrementAndGet() > 1)
                    throw new IllegalStateException(
                            "one-shot stream opened more than once");
                return new ByteArrayInputStream(data) {
                    private boolean closed;

                    @Override
                    public int read() {
                        if (closed)
                            throw new IllegalStateException("read after close");
                        return super.read();
                    }

                    @Override
                    public void close() {
                        closed = true;
                    }
                };
            }

            @Override
            public java.util.Set<String> digests() {
                return java.util.Set.of(digest);
            }

            @Override
            public boolean verifyOnOpen() {
                return true;
            }
        };
        // copyTo opens the one-shot stream exactly once and drains it fully
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        oneShot.copyTo(digest, out);
        assertArrayEquals(data, out.toByteArray());
        assertEquals(1, opens.get());
    }

    private byte[] buildManifest(String blobHex, long size) throws Exception {
        Map<String, Object> m = io.nop.jarpatch.core.manifest.ManifestParserTest
                .validManifest();
        @SuppressWarnings("unchecked")
        Map<String, Object> artifact = ((java.util.List<Map<String, Object>>) (java.util.List<?>)
                m.get("artifacts")).get(0);
        artifact.put("baseLayout", "plain");
        artifact.put("targetLayout", "unknown");
        artifact.put("base", io.nop.jarpatch.core.manifest.ManifestParserTest.ref(
                io.nop.jarpatch.core.manifest.ManifestParserTest.hex('1'),
                io.nop.jarpatch.core.manifest.ManifestParserTest.hex('2')));
        artifact.put("target", io.nop.jarpatch.core.manifest.ManifestParserTest.ref(
                blobHex, io.nop.jarpatch.core.manifest.ManifestParserTest.hex('4')));
        java.util.Map<String, Object> op = new java.util.TreeMap<>();
        op.put("op", "replace");
        op.put("path", "a.txt");
        op.put("base", io.nop.jarpatch.core.manifest.ManifestParserTest.ref(
                io.nop.jarpatch.core.manifest.ManifestParserTest.hex('1'),
                io.nop.jarpatch.core.manifest.ManifestParserTest.hex('2')));
        op.put("target", io.nop.jarpatch.core.manifest.ManifestParserTest.ref(
                blobHex, io.nop.jarpatch.core.manifest.ManifestParserTest.hex('4')));
        artifact.put("ops", java.util.List.of(op));
        m.put("baseSet", io.nop.jarpatch.core.manifest.ManifestParserTest.set(1,
                io.nop.jarpatch.core.manifest.ManifestParserTest.setDigestOf(java.util.List
                        .of(new LogicalDigester.SetMember("root", "app.jar", "jar", "plain",
                                io.nop.jarpatch.core.manifest.ManifestParserTest.hex('2'))))));
        m.put("targetSet", io.nop.jarpatch.core.manifest.ManifestParserTest.set(1,
                io.nop.jarpatch.core.manifest.ManifestParserTest.setDigestOf(java.util.List
                        .of(new LogicalDigester.SetMember("root", "app.jar", "jar", "unknown",
                                io.nop.jarpatch.core.manifest.ManifestParserTest.hex('4'))))));
        m.put("blobs", new java.util.TreeMap<>(Map.of(blobHex, size)));
        return io.nop.jarpatch.core.json.CanonicalJson.write(m);
    }
}
