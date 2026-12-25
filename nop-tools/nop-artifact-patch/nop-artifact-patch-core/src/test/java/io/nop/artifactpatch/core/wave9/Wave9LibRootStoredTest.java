package io.nop.artifactpatch.core.wave9;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.scanner.ContainerView;
import io.nop.artifactpatch.core.scanner.EntryRecord;
import io.nop.artifactpatch.core.scanner.JarScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 9 Phase 3 (roadmap WI60): nested archives DIRECTLY under the Spring
 * Boot lib roots (BOOT-INF/lib; war: WEB-INF/lib + WEB-INF/lib-provided) are
 * forced STORED for add/replace/nested in every op form; violations fail
 * NJP-LAYOUT-INVALID at create. The constraint applies only to the outer
 * container entry — entries inside a nested lib jar follow the child
 * artifact's own layout.
 */
class Wave9LibRootStoredTest {
    @TempDir
    Path tmp;

    static final byte[] A = "alpha-content".getBytes(StandardCharsets.UTF_8);
    static final byte[] C = "charlie-content".getBytes(StandardCharsets.UTF_8);

    interface JarWriter {
        void write(ZipOutputStream zos) throws java.io.IOException;
    }

    private Path jar(String name, JarWriter writer) throws Exception {
        Path p = tmp.resolve(name);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) {
            writer.write(zos);
        }
        return p;
    }

    private static void put(ZipOutputStream zos, String name, byte[] data, int method,
            long time) throws java.io.IOException {
        ZipEntry e = new ZipEntry(name);
        e.setMethod(method);
        e.setTime(time);
        if (method == ZipEntry.STORED) {
            e.setSize(data == null ? 0 : data.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            if (data != null)
                crc.update(data);
            e.setCrc(crc.getValue());
        }
        zos.putNextEntry(e);
        if (data != null)
            zos.write(data);
        zos.closeEntry();
    }

    private static void writeManifest(ZipOutputStream zos, String libRoot)
            throws java.io.IOException {
        String manifest = "Manifest-Version: 1.0\r\nSpring-Boot-Version: 3.2.0\r\n"
                + "Spring-Boot-Lib: " + libRoot + "\r\nStart-Class: demo.App\r\n\r\n";
        put(zos, "META-INF/MANIFEST.MF", manifest.getBytes(StandardCharsets.UTF_8),
                ZipEntry.DEFLATED, 1000L);
    }

    private Path bootJar(String name, String[] cpJars, JarWriter tail) throws Exception {
        return jar(name, z -> {
            writeManifest(z, "BOOT-INF/lib/");
            put(z, "BOOT-INF/classes/app.txt", A, ZipEntry.DEFLATED, 1000L);
            put(z, "BOOT-INF/classpath.idx", cpIdx("BOOT-INF/lib/", cpJars),
                    ZipEntry.DEFLATED, 1000L);
            put(z, "BOOT-INF/lib/keep.jar", nested("keep", A), ZipEntry.STORED, 1000L);
            tail.write(z);
        });
    }

    private Path warJar(String name, String[] cpJars, JarWriter tail) throws Exception {
        return jar(name, z -> {
            writeManifest(z, "WEB-INF/lib/");
            put(z, "WEB-INF/classes/app.txt", A, ZipEntry.DEFLATED, 1000L);
            put(z, "BOOT-INF/classpath.idx", cpIdx("WEB-INF/lib/", cpJars),
                    ZipEntry.DEFLATED, 1000L);
            put(z, "WEB-INF/lib/keep.jar", nested("keep", A), ZipEntry.STORED, 1000L);
            tail.write(z);
        });
    }

    /** classpath.idx text exactly as IndexNormalizer rebuilds it (sorted jars). */
    private static byte[] cpIdx(String root, String[] jars) {
        List<String> sorted = new ArrayList<>(List.of(jars));
        Collections.sort(sorted);
        StringBuilder sb = new StringBuilder();
        for (String j : sorted)
            sb.append("- \"").append(j).append("\"\n");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** A small nested zip container with one DEFLATED text entry. */
    private byte[] nested(String marker, byte[] content) {
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            try (ZipOutputStream zos = new ZipOutputStream(bos)) {
                put(zos, "i.txt", content, ZipEntry.DEFLATED, 1000L);
                put(zos, marker + ".txt", marker.getBytes(StandardCharsets.UTF_8),
                        ZipEntry.DEFLATED, 1000L);
                // large random payload keeps the child-level patch cheaper
                // than the whole-entry replace (§6.4 cost rule)
                put(zos, "big.dat", big(), ZipEntry.DEFLATED, 1000L);
            }
            return bos.toByteArray();
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static byte[] big() {
        byte[] big = new byte[50_000];
        new java.util.Random(7).nextBytes(big);
        return big;
    }

    private int methodOf(Path file, String entry) throws Exception {
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry ze = zip.getEntry(entry);
            assertNotNull(ze, "entry missing: " + entry);
            return ze.getMethod();
        }
    }

    @Test
    void addedLibJarUnderBootLibRootIsWrittenStored() throws Exception {
        // nested-carrier change (add-of-nested is not representable in the v1
        // manifest contract): the lib jar changes internally, the parent keeps
        // the entry as a nested op — the lib-root rule forces the carrier STORED
        Path base = bootJar("boot-base.jar",
                new String[] {"BOOT-INF/lib/keep.jar", "BOOT-INF/lib/newlib.jar"},
                z -> put(z, "BOOT-INF/lib/newlib.jar", nested("newlib", A),
                        ZipEntry.STORED, 1000L));
        Path target = bootJar("boot-target.jar",
                new String[] {"BOOT-INF/lib/keep.jar", "BOOT-INF/lib/newlib.jar"},
                z -> put(z, "BOOT-INF/lib/newlib.jar", nested("newlib", C),
                        ZipEntry.STORED, 1000L));
        Path patch = tmp.resolve("boot.njp");
        new PatchCreator().create(base, target, patch,
                PatchCreator.Options.defaults());
        Path out = tmp.resolve("boot-out.jar");
        new PatchApplier().applySingle(patch, base, out, PatchApplier.Options.logical());
        assertEquals(ZipEntry.STORED,
                methodOf(out, "BOOT-INF/lib/newlib.jar"),
                "new lib jar directly under BOOT-INF/lib must be STORED");
        assertEquals(ZipEntry.STORED, methodOf(out, "BOOT-INF/lib/keep.jar"));
    }

    @Test
    void createRejectsDeflatedNestedLibJarWithLayoutInvalid() throws Exception {
        Path base = bootJar("ok-base.jar", new String[] {"BOOT-INF/lib/keep.jar"}, z -> {
        });
        Path target = bootJar("bad-target.jar", new String[] {"BOOT-INF/lib/keep.jar"},
                z -> put(z, "BOOT-INF/lib/bad.jar", nested("bad", C),
                        ZipEntry.DEFLATED, 1000L));
        Path patch = tmp.resolve("bad.njp");
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new PatchCreator().create(base, target, patch,
                        PatchCreator.Options.defaults()));
        assertEquals(ArtifactPatchErrors.LAYOUT_INVALID, e.getErrorCode());
    }

    @Test
    void warLibProvidedRootIsEnforcedBothWays() throws Exception {
        // negative: DEFLATED nested jar directly under WEB-INF/lib-provided
        Path okBase = warJar("war-base.jar", new String[] {"WEB-INF/lib/keep.jar"}, z -> {
        });
        Path badTarget = warJar("war-bad.jar", new String[] {"WEB-INF/lib/keep.jar"},
                z -> put(z, "WEB-INF/lib-provided/bad.jar", nested("bad", C),
                        ZipEntry.DEFLATED, 1000L));
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new PatchCreator().create(okBase, badTarget, tmp.resolve("w.njp"),
                        PatchCreator.Options.defaults()));
        assertEquals(ArtifactPatchErrors.LAYOUT_INVALID, e.getErrorCode());

        // positive: a changed lib-provided carrier is written STORED by the
        // nested op (lib-provided is a war lib root for the §5.8 rule)
        Path changedBase = warJar("war2-base.jar", new String[] {"WEB-INF/lib/keep.jar"},
                z -> put(z, "WEB-INF/lib-provided/prov.jar", nested("prov", A),
                        ZipEntry.STORED, 1000L));
        Path changedTarget = warJar("war2-target.jar", new String[] {"WEB-INF/lib/keep.jar"},
                z -> put(z, "WEB-INF/lib-provided/prov.jar", nested("prov", C),
                        ZipEntry.STORED, 1000L));
        Path patch = tmp.resolve("war.njp");
        new PatchCreator().create(changedBase, changedTarget, patch,
                PatchCreator.Options.defaults());
        Path out = tmp.resolve("war-out.jar");
        new PatchApplier().applySingle(patch, changedBase, out,
                PatchApplier.Options.logical());
        assertEquals(ZipEntry.STORED, methodOf(out, "WEB-INF/lib-provided/prov.jar"));
    }

    @Test
    void entriesInsideNestedLibJarKeepTheirOwnLayout() throws Exception {
        // the lib jar is a plain jar: its internal entry stays DEFLATED —
        // the outer lib-root constraint never reaches into the child artifact
        Path base = bootJar("inner-base.jar",
                new String[] {"BOOT-INF/lib/app-lib.jar", "BOOT-INF/lib/keep.jar"},
                z -> put(z, "BOOT-INF/lib/app-lib.jar", nested("inner", A),
                        ZipEntry.STORED, 1000L));
        Path target = bootJar("inner-target.jar",
                new String[] {"BOOT-INF/lib/app-lib.jar", "BOOT-INF/lib/keep.jar"},
                z -> put(z, "BOOT-INF/lib/app-lib.jar", nested("inner", C),
                        ZipEntry.STORED, 1000L));
        Path patch = tmp.resolve("inner.njp");
        new PatchCreator().create(base, target, patch, PatchCreator.Options.defaults());
        Path out = tmp.resolve("inner-out.jar");
        new PatchApplier().applySingle(patch, base, out, PatchApplier.Options.logical());
        try (ZipFile outer = new ZipFile(out.toFile(), StandardCharsets.UTF_8);
             ZipFile lib = new ZipFile(extract(outer, "BOOT-INF/lib/app-lib.jar").toFile(),
                     StandardCharsets.UTF_8)) {
            assertEquals(ZipEntry.DEFLATED, lib.getEntry("i.txt").getMethod(),
                    "child artifact layout is independent of the lib-root rule");
        }
    }

    private Path extract(ZipFile zip, String entry) throws Exception {
        Path out = Files.createTempFile("wave9-extract-", ".jar");
        try (var in = zip.getInputStream(zip.getEntry(entry))) {
            Files.copy(in, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        return out;
    }

    @Test
    void intakeRejectsEntryMethodOtherThanStoredOrDeflated() throws Exception {
        // build a valid STORED zip, then flip the central-directory method
        // field to 99: intake must reject any method other than 0/8
        Path good = jar("method-ok.jar", z -> put(z, "x.bin",
                "payload".getBytes(StandardCharsets.UTF_8), ZipEntry.STORED, 1000L));
        byte[] raw = Files.readAllBytes(good);
        int cd = indexOf(raw, new byte[] {(byte) 0x50, 'K', 0x01, 0x02});
        assertTrue(cd > 0, "central directory signature found");
        raw[cd + 10] = 99; // CD method field (offset +10 within the CEN header)
        Path bad = tmp.resolve("method99.jar");
        Files.write(bad, raw);

        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new JarScanner().scan(bad));
        // fail closed: either the explicit §5.8 intake rejection or the JDK
        // ZipFile CEN validation (surfaced as NJP-NESTED-INVALID); never a
        // silent pass-through of a method other than 0/8
        assertTrue(ArtifactPatchErrors.LAYOUT_INVALID.equals(e.getErrorCode())
                || ArtifactPatchErrors.NESTED_INVALID.equals(e.getErrorCode()),
                "unexpected error code: " + e.getErrorCode());
    }

    private static int indexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++)
                if (hay[i + j] != needle[j])
                    continue outer;
            return i;
        }
        return -1;
    }
}
