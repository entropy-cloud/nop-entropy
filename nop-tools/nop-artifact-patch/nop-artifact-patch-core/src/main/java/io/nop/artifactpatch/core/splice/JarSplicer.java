package io.nop.artifactpatch.core.splice;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.manifest.Op;
import io.nop.artifactpatch.core.scanner.ContainerView;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Deterministic jar writers (design §7.4 details, §5.1 canonical rules).
 *
 * - splice profile ({@code nop-jar-splice-v1}): base entry order, unchanged
 *   entries copied with content/method/time preserved, ops applied per entry,
 *   new entries inserted in UTF-8 name order. This is the apply profile and
 *   the {@code target.raw} replay constructor.
 * - canonical profile ({@code nop-jar-canonical-v1}): manifest first (if
 *   present), remaining entries sorted by UTF-8 name, fixed time
 *   1980-02-01T00:00:00Z, no directory entries, DEFLATED level 6 or all-STORED.
 */
public final class JarSplicer {
    public static final String PROFILE_SPLICE = "nop-jar-splice-v1";
    public static final String PROFILE_CANONICAL = "nop-jar-canonical-v1";
    static final long FIXED_TIME_MILLIS = 283996800L * 1000L;
    public static final String MANIFEST_ENTRY = "META-INF/MANIFEST.MF";

    private JarSplicer() {
    }

    /**
     * Replays ops on top of the actual base container bytes (design §3.5: the
     * target.raw constructor). Ops are addressed by entry path; blob bytes are
     * resolved through {@code blobSource} by digest. remove ops drop entries,
     * replace/nested swap content (nested forced STORED), adds append in
     * UTF-8 name order with the fixed time.
     */
    public static Path splice(Path baseFile, List<Op> ops, Function<String, byte[]> blobSource)
            throws IOException {
        return splice(baseFile, ops, blobSource, Map.of());
    }

    /**
     * Splice with nested-child materialization (design §7.4 post-order):
     * {@code nestedChildren} maps entry path → rebuilt child jar bytes produced
     * by the child artifact; the entry is written per {@code op.stored}
     * (STORED forced for Spring Boot layouts, Wave 3).
     */
    public static Path splice(Path baseFile, List<Op> ops, Function<String, byte[]> blobSource,
            Map<String, byte[]> nestedChildren) throws IOException {
        return splice(baseFile, ops, blobSource, nestedChildren, List.of(), false);
    }

    /**
     * Splice with the §5.8 write-time method policy (plan 2669 Phase 3):
     * {@code libRoots} are the enforcement lib roots of the artifact being
     * written (nested archives directly under them are forced STORED in every
     * op form); {@code forceStored} forces entries written by this patch
     * (add/replace/nested) to STORED — unchanged entries are still copied
     * byte-for-byte with their original method.
     */
    public static Path splice(Path baseFile, List<Op> ops, Function<String, byte[]> blobSource,
            Map<String, byte[]> nestedChildren, List<String> libRoots, boolean forceStored)
            throws IOException {
        Map<String, StreamOpener> childOpeners = new java.util.LinkedHashMap<>();
        for (var e : nestedChildren.entrySet()) {
            byte[] bytes = e.getValue();
            childOpeners.put(e.getKey(), () -> new ByteArrayInputStream(bytes));
        }
        return spliceStreaming(baseFile, ops,
                digest -> {
                    byte[] bytes = blobSource.apply(digest);
                    return bytes == null ? null : () -> new ByteArrayInputStream(bytes);
                },
                childOpeners, libRoots, forceStored);
    }

    /**
     * Streaming splice with file-backed nested children: {@code nestedChildren}
     * maps entry path → rebuilt child jar file; payload streams are opened per
     * pass and never buffered whole (design §7.11).
     */
    public static Path spliceStreamingFiles(Path baseFile, List<Op> ops,
            Function<String, StreamOpener> blobOpener, Map<String, Path> nestedChildren,
            List<String> libRoots, boolean forceStored) throws IOException {
        Map<String, StreamOpener> childOpeners = new java.util.LinkedHashMap<>();
        for (var e : nestedChildren.entrySet()) {
            Path file = e.getValue();
            childOpeners.put(e.getKey(), () -> java.nio.file.Files.newInputStream(file));
        }
        return spliceStreaming(baseFile, ops, blobOpener, childOpeners, libRoots, forceStored);
    }

    /**
     * Streaming splice core (design §7.11): base entries stream through the
     * output, blob payloads and nested children are streamed through
     * {@link StreamOpener}s, STORED entries keep the §7.4 two-pass write.
     */
    public static Path spliceStreaming(Path baseFile, List<Op> ops,
            Function<String, StreamOpener> blobOpener, Map<String, StreamOpener> nestedChildren,
            List<String> libRoots, boolean forceStored) throws IOException {
        // replace-all is exclusive (§4.3 invariant 2): the output is the blob bytes
        for (Op op : ops) {
            if ("replace-all".equals(op.op())) {
                Path out = Files.createTempFile("nop-artifact-patch-splice-", ".jar");
                try {
                    StreamOpener opener = blobOpener.apply(op.target().raw());
                    if (opener == null)
                        throw new ArtifactPatchException(ArtifactPatchErrors.BLOB_MISSING,
                                "replace-all payload blob missing").param("blob", op.target().raw());
                    try (InputStream in = opener.open()) {
                        Files.copy(in, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (IOException e) {
                    tryDelete(out);
                    throw e;
                }
                return out;
            }
        }
        Map<String, Op> byPath = new TreeMap<>(ContainerView::compareUtf8);
        for (Op op : ops)
            if (op.path() != null)
                byPath.put(op.path(), op);
        Path out = Files.createTempFile("nop-artifact-patch-splice-", ".jar");
        try (ZipFile base = new ZipFile(baseFile.toFile(), ZipFile.OPEN_READ, StandardCharsets.UTF_8);
             ZipOutputStream zos = open(out)) {
            var entries = base.entries();
            while (entries.hasMoreElements()) {
                ZipEntry ze = entries.nextElement();
                String name = ze.getName();
                if (ze.isDirectory()) {
                    copyDirectory(zos, ze);
                    continue;
                }
                Op op = byPath.remove(name);
                if (op != null && "remove".equals(op.op()))
                    continue;
                if (op != null && "replace".equals(op.op())) {
                    StreamOpener opener = blobOpener.apply(op.target().raw());
                    if (opener == null)
                        throw new ArtifactPatchException(ArtifactPatchErrors.BLOB_MISSING,
                                "replace payload blob missing").param("blob", op.target().raw());
                    int method = WriteMethods.decideMethod("replace", name, ze.getMethod(),
                            op.stored(), isZipOpener(opener), libRoots);
                    writeEntry(zos, name, ze.getTime(), forceStored(forceStored, method),
                            opener);
                } else if (op != null && "nested".equals(op.op())) {
                    StreamOpener child = nestedChildren.get(name);
                    if (child == null)
                        throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                                "nested op without materialized child bytes").param("path", name);
                    int method = WriteMethods.decideMethod("nested", name, ze.getMethod(),
                            op.stored(), true, libRoots);
                    writeEntry(zos, name, ze.getTime(), forceStored(forceStored, method),
                            child);
                } else {
                    // unchanged: preserve content, method and time
                    writeEntry(zos, name, ze.getTime(), ze.getMethod(), () -> base.getInputStream(ze));
                }
            }
            List<Op> adds = byPath.values().stream()
                    .filter(o -> "add".equals(o.op()))
                    .sorted((x, y) -> ContainerView.compareUtf8(x.path(), y.path()))
                    .toList();
            adds.forEach(o -> byPath.remove(o.path()));
            for (Op add : adds) {
                StreamOpener opener = blobOpener.apply(add.target().raw());
                if (opener == null)
                    throw new ArtifactPatchException(ArtifactPatchErrors.BLOB_MISSING,
                            "add payload blob missing").param("blob", add.target().raw());
                int method = WriteMethods.decideMethod("add", add.path(), ZipEntry.DEFLATED,
                        add.stored(), isZipOpener(opener), libRoots);
                writeEntry(zos, add.path(), FIXED_TIME_MILLIS,
                        forceStored(forceStored, method), opener);
            }
            // base-less nested adds (added nested archives): entries absent
            // from the base, written from the materialized child bytes
            List<Op> nestedAdds = byPath.values().stream()
                    .filter(o -> "nested".equals(o.op()) && o.base() == null)
                    .sorted((x, y) -> ContainerView.compareUtf8(x.path(), y.path()))
                    .toList();
            for (Op nestedAdd : nestedAdds) {
                StreamOpener child = nestedChildren.get(nestedAdd.path());
                if (child == null)
                    throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                            "nested op without materialized child bytes")
                            .param("path", nestedAdd.path());
                int method = WriteMethods.decideMethod("nested", nestedAdd.path(),
                        ZipEntry.DEFLATED, nestedAdd.stored(), true, libRoots);
                writeEntry(zos, nestedAdd.path(), FIXED_TIME_MILLIS,
                        forceStored(forceStored, method), child);
            }
            nestedAdds.forEach(o -> byPath.remove(o.path()));
            if (!byPath.isEmpty())
                throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                        "ops reference paths absent from base and not adds")
                        .param("left", byPath.keySet().toString());
            zos.finish();
        } catch (IOException e) {
            tryDelete(out);
            throw e;
        } catch (RuntimeException e) {
            tryDelete(out);
            throw e;
        }
        return out;
    }

    /** Canonical writer: name→bytes map written deterministically. */
    public static Path canonical(Map<String, byte[]> entries, boolean stored) throws IOException {
        Path out = Files.createTempFile("nop-artifact-patch-canonical-", ".jar");
        TreeMap<String, byte[]> sorted = new TreeMap<>(ContainerView::compareUtf8);
        sorted.putAll(entries);
        try (ZipOutputStream zos = open(out)) {
            byte[] manifest = sorted.remove(MANIFEST_ENTRY);
            if (manifest != null)
                writeEntry(zos, MANIFEST_ENTRY, manifest,
                        stored ? ZipEntry.STORED : ZipEntry.DEFLATED, FIXED_TIME_MILLIS);
            for (var e : sorted.entrySet()) {
                if (e.getKey().endsWith("/")) // canonical profile writes no directory entries
                    continue;
                writeEntry(zos, e.getKey(), e.getValue(),
                        stored ? ZipEntry.STORED : ZipEntry.DEFLATED, FIXED_TIME_MILLIS);
            }
            zos.finish();
        } catch (IOException e) {
            tryDelete(out);
            throw e;
        } catch (RuntimeException e) {
            tryDelete(out);
            throw e;
        }
        return out;
    }

    private static ZipOutputStream open(Path p) throws IOException {
        ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p), StandardCharsets.UTF_8);
        zos.setLevel(6);
        return zos;
    }

    private static void copyDirectory(ZipOutputStream zos, ZipEntry ze) throws IOException {
        ZipEntry e = new ZipEntry(ze.getName());
        e.setTime(ze.getTime());
        zos.putNextEntry(e);
        zos.closeEntry();
    }

    public static void writeEntry(ZipOutputStream zos, String name, byte[] data, int method, long time)
            throws IOException {
        writeEntry(zos, name, time, method, () -> new ByteArrayInputStream(data));
    }

    /**
     * §7.4 STORED two-pass streaming write: the local file header carries
     * uncompressed size, compressed size (= size) and CRC32 before the data,
     * and no data descriptor is emitted. Pass 1 counts size/CRC from the
     * content stream; pass 2 writes the bytes. The entry is never re-buffered
     * on the write path (file/blob-backed stream openers plug in here).
     */
    public static void writeEntry(ZipOutputStream zos, String name, long time, int method,
            StreamOpener opener) throws IOException {
        ZipEntry e = new ZipEntry(name);
        if (time >= 0)
            e.setTime(time);
        e.setMethod(method);
        if (method == ZipEntry.STORED) {
            long[] sizeCrc = countPass(opener); // pass 1: counting stream
            e.setSize(sizeCrc[0]);
            e.setCrc(sizeCrc[1]);
        }
        zos.putNextEntry(e);
        try (InputStream in = opener.open()) { // pass 2: content write
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) != -1)
                zos.write(buf, 0, r);
        }
        zos.closeEntry();
    }

    /** Content source opened once per pass; never buffered whole. */
    public interface StreamOpener {
        InputStream open() throws IOException;
    }

    private static long[] countPass(StreamOpener opener) throws IOException {
        CRC32 crc = new CRC32();
        long size = 0;
        try (InputStream in = opener.open()) {
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) != -1) {
                size += r;
                crc.update(buf, 0, r);
            }
        }
        return new long[] { size, crc.getValue() };
    }

    private static int forceStored(boolean forceStored, int method) {
        return forceStored ? ZipEntry.STORED : method;
    }

    /** NESTED-identification of an opened payload: zip magic, content-based (§3.3). */
    private static boolean isZipOpener(StreamOpener opener) throws IOException {
        try (InputStream in = opener.open()) {
            byte[] head = in.readNBytes(4);
            return head.length >= 4 && head[0] == 'P' && head[1] == 'K'
                    && ((head[2] == 3 && head[3] == 4) || (head[2] == 5 && head[3] == 6));
        }
    }

    /** NESTED-identification of blob bytes: zip magic, content-based (§3.3). */
    private static boolean isZipContent(byte[] data) {
        return data.length >= 4 && data[0] == 'P' && data[1] == 'K'
                && ((data[2] == 3 && data[3] == 4) || (data[2] == 5 && data[3] == 6));
    }

    private static void tryDelete(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // temp file cleanup is best-effort; the failure path already surfaced
        }
    }
}
