package io.nop.artifactpatch.core.wave9;

import io.nop.artifactpatch.core.applier.ApplyReport;
import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.scanner.ContainerView;
import io.nop.artifactpatch.core.scanner.JarScanner;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Memory-bound acceptance (design §7.11, plan 2669 Phase 6): create + apply of
 * a container carrying a ≥512 MiB single entry must complete under a
 * constrained heap (run standalone with {@code -DargLine=-Xmx256m}) without
 * OOM, with correct digests. The fixture's big entry is a sparse file section
 * (zeros via {@link RandomAccessFile#setLength}), so disk cost stays low.
 * Skipped by assumption when the heap is not constrained (default suite stays
 * green and fast; run with the explicit small heap for the bound proof).
 */
@Tag("memory-bound")
class Wave9StreamingMemoryBoundTest {
    private static final long BIG = 512L << 20; // 512 MiB

    @TempDir
    Path tmp;

    /** Sparse STORED 512 MiB zero entry, hand-built zip (hole via setLength). */
    private Path jarWithSparseEntry(Path file, String entryName, boolean withBig)
            throws Exception {
        CRC32 zerosCrc = new CRC32();
        byte[] chunk = new byte[1 << 16];
        if (withBig)
            for (long left = BIG; left > 0; left -= chunk.length)
                zerosCrc.update(chunk, 0, (int) Math.min(left, chunk.length));
        byte[] small = ("small-content-" + (withBig ? "target" : "base"))
                .getBytes(StandardCharsets.UTF_8);
        CRC32 smallCrc = new CRC32();
        smallCrc.update(small);
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
            raf.setLength(0);
            // unbuffered adapter: every write lands immediately, so
            // raf.getFilePointer() offsets stay accurate (no buffering)
            java.io.DataOutputStream out = new java.io.DataOutputStream(
                    new java.io.OutputStream() {
                        @Override
                        public void write(int b) throws java.io.IOException {
                            raf.write(b);
                        }

                        @Override
                        public void write(byte[] b, int off, int len)
                                throws java.io.IOException {
                            raf.write(b, off, len);
                        }
                    });
            long smallOffset = raf.getFilePointer();
            writeLocal(out, "a.txt", small, ZipEntry.STORED, small.length, small.length,
                    smallCrc.getValue());
            long bigOffset = 0;
            if (withBig) {
                bigOffset = raf.getFilePointer();
                writeLocal(out, entryName, null, ZipEntry.STORED, BIG, BIG,
                        zerosCrc.getValue());
                // sparse hole: extend the file with zeros without writing them
                long afterData = bigOffset + 30 + entryName.length() + BIG;
                raf.setLength(afterData);
                raf.seek(afterData);
            } else {
                // no big entry: nothing to flush (unbuffered)
            }
            long cenOffset = raf.getFilePointer();
            writeCentral(out, "a.txt", small.length, smallCrc.getValue(), smallOffset);
            if (withBig)
                writeCentral(out, entryName, BIG, zerosCrc.getValue(), bigOffset);
            long cenSize = raf.getFilePointer() - cenOffset;
            // EOCD (little-endian)
            leInt(out, 0x06054b50L);
            leShort(out, 0);
            leShort(out, 0);
            leShort(out, withBig ? 2 : 1);
            leShort(out, withBig ? 2 : 1);
            leInt(out, cenSize);
            leInt(out, cenOffset);
            leShort(out, 0);
        }
        return file;
    }

    /** zip layout is little-endian: explicit LE writers over the RAF adapter. */
    private void leShort(java.io.OutputStream out, int v) throws Exception {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
    }

    private void leInt(java.io.OutputStream out, long v) throws Exception {
        out.write((int) (v & 0xFF));
        out.write((int) ((v >>> 8) & 0xFF));
        out.write((int) ((v >>> 16) & 0xFF));
        out.write((int) ((v >>> 24) & 0xFF));
    }

    private void writeLocal(java.io.DataOutputStream out, String name, byte[] data,
            int method, long size, long csize, long crc) throws Exception {
        leInt(out, 0x04034b50L);
        leShort(out, 20); // version
        leShort(out, 0);  // flags
        leShort(out, method);
        leShort(out, 0); leShort(out, 0); // time/date
        leInt(out, crc);
        leInt(out, csize);
        leInt(out, size);
        leShort(out, name.length());
        leShort(out, 0); // extra
        out.write(name.getBytes(StandardCharsets.UTF_8));
        if (data != null)
            out.write(data);
    }

    private void writeCentral(java.io.DataOutputStream out, String name, long size,
            long crc, long offset) throws Exception {
        leInt(out, 0x02014b50L);
        leShort(out, 20); leShort(out, 20);
        leShort(out, 0); leShort(out, ZipEntry.STORED);
        leShort(out, 0); leShort(out, 0);
        leInt(out, crc); leInt(out, size); leInt(out, size);
        leShort(out, name.length());
        leShort(out, 0); leShort(out, 0); leShort(out, 0);
        leShort(out, 0); leInt(out, 0);
        leInt(out, offset);
        out.write(name.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void createAndApplyLargeSparseEntryUnderConstrainedHeap() throws Exception {
        Assumptions.assumeTrue(Runtime.getRuntime().maxMemory() <= 1L << 30,
                "memory-bound proof requires a constrained heap "
                        + "(run with -DargLine=-Xmx256m); skipping on unconstrained heap");
        Path base = jarWithSparseEntry(tmp.resolve("base.jar"), "big.bin", false);
        Path target = jarWithSparseEntry(tmp.resolve("target.jar"), "big.bin", true);
        Path patch = tmp.resolve("p.nap");
        Path output = tmp.resolve("out.jar");

        PatchCreator.CreateReport cr = new PatchCreator().create(base, target, patch,
                PatchCreator.Options.defaults());
        assertTrue(Files.exists(patch));
        assertTrue(cr.patchSize() > 0);
        ApplyReport ar = new PatchApplier().applySingle(patch, base, output,
                PatchApplier.Options.logical());
        assertEquals("applied", ar.overallState());
        assertTrue(Files.exists(output));

        // correctness: the rebuilt container's logical identity equals the target's
        ContainerView outView = new JarScanner().scan(output);
        ContainerView tgtView = new JarScanner().scan(target);
        assertEquals(LogicalDigester.containerLogical(tgtView),
                LogicalDigester.containerLogical(outView));
    }
}
