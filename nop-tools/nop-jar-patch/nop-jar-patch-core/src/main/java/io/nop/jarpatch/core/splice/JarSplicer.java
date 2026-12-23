package io.nop.jarpatch.core.splice;

import io.nop.jarpatch.core.JarPatchErrors;
import io.nop.jarpatch.core.JarPatchException;
import io.nop.jarpatch.core.manifest.Op;
import io.nop.jarpatch.core.scanner.ContainerView;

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
        // replace-all is exclusive (§4.3 invariant 2): the output is the blob bytes
        for (Op op : ops) {
            if ("replace-all".equals(op.op())) {
                Path out = Files.createTempFile("nop-jar-patch-splice-", ".jar");
                try {
                    Files.write(out, blobSource.apply(op.target().raw()));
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
        Path out = Files.createTempFile("nop-jar-patch-splice-", ".jar");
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
                    writeEntry(zos, name, blobSource.apply(op.target().raw()),
                            ze.getMethod(), ze.getTime());
                } else if (op != null && "nested".equals(op.op())) {
                    byte[] child = nestedChildren.get(name);
                    if (child == null)
                        throw new JarPatchException(JarPatchErrors.MANIFEST_INVARIANT,
                                "nested op without materialized child bytes").param("path", name);
                    int method = op.stored() ? ZipEntry.STORED : ze.getMethod();
                    writeEntry(zos, name, child, method, ze.getTime());
                } else {
                    // unchanged: preserve content, method and time
                    writeEntry(zos, name, read(base, ze), ze.getMethod(), ze.getTime());
                }
            }
            List<Op> adds = byPath.values().stream()
                    .filter(o -> "add".equals(o.op()))
                    .sorted((x, y) -> ContainerView.compareUtf8(x.path(), y.path()))
                    .toList();
            adds.forEach(o -> byPath.remove(o.path()));
            for (Op add : adds)
                writeEntry(zos, add.path(), blobSource.apply(add.target().raw()),
                        ZipEntry.DEFLATED, FIXED_TIME_MILLIS);
            if (!byPath.isEmpty())
                throw new JarPatchException(JarPatchErrors.MANIFEST_INVARIANT,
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
        Path out = Files.createTempFile("nop-jar-patch-canonical-", ".jar");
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
        ZipEntry e = new ZipEntry(name);
        if (time >= 0)
            e.setTime(time);
        e.setMethod(method);
        if (method == ZipEntry.STORED) {
            e.setSize(data.length);
            CRC32 crc = new CRC32();
            crc.update(data);
            e.setCrc(crc.getValue());
        }
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    private static byte[] read(ZipFile zip, ZipEntry ze) throws IOException {
        long size = ze.getSize();
        if (size >= 0 && size <= Integer.MAX_VALUE) {
            byte[] buf = new byte[(int) size];
            int off = 0;
            try (InputStream in = zip.getInputStream(ze)) {
                int r;
                while (off < buf.length && (r = in.read(buf, off, buf.length - off)) != -1)
                    off += r;
                if (off == buf.length)
                    return buf;
            }
        }
        return readCounting(zip, ze);
    }

    private static byte[] readCounting(ZipFile zip, ZipEntry ze) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (InputStream in = zip.getInputStream(ze)) {
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) != -1)
                out.write(buf, 0, r);
        }
        return out.toByteArray();
    }

    private static void tryDelete(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // temp file cleanup is best-effort; the failure path already surfaced
        }
    }
}
