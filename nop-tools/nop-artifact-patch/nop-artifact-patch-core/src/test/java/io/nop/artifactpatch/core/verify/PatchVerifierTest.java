package io.nop.artifactpatch.core.verify;

import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.creator.PatchCreator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PatchVerifierTest {
    @TempDir
    Path tmp;

    private Path jar(String name, String name2, byte[] data) throws Exception {
        Path p = tmp.resolve(name);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) {
            for (String n : new String[] {name2}) {
                ZipEntry e = new ZipEntry(n);
                e.setTime(1000L);
                zos.putNextEntry(e);
                zos.write(data);
                zos.closeEntry();
            }
        }
        return p;
    }

    private Path patch(String base, String target, String patchName) throws Exception {
        Path b = tmp.resolve(base);
        Path t = tmp.resolve(target);
        byte[] big = pseudo(80_000);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(b))) {
            put(zos, "a.txt", "alpha".getBytes(StandardCharsets.UTF_8));
            put(zos, "big.txt", big);
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(t))) {
            put(zos, "a.txt", "charlie-new".getBytes(StandardCharsets.UTF_8));
            put(zos, "big.txt", big);
        }
        Path p = tmp.resolve(patchName);
        new PatchCreator().create(b, t, p, PatchCreator.Options.defaults());
        return p;
    }

    private static byte[] pseudo(int n) {
        byte[] o = new byte[n];
        new java.util.Random(42).nextBytes(o);
        return o;
    }

    private void put(ZipOutputStream zos, String name, byte[] data) throws java.io.IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTime(1000L);
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    @Test
    void validUnsignedPatchVerifiesWithWarning() throws Exception {
        Path p = patch("v-base.jar", "v-target.jar", "v.njp");
        PatchVerifier.VerifyReport r = new PatchVerifier().verify(p);
        assertTrue(r.ok());
        assertTrue(r.warnings().stream().anyMatch(w -> "NJP-UNSIGNED-PATCH".equals(w.get("code"))));
        assertTrue(r.manifestDigest().matches("[0-9a-f]{64}"));
    }

    @Test
    void signedPatchRejectedWithoutTrustSource() throws Exception {
        Path p = patch("s-base.jar", "s-target.jar", "s.njp");
        // forge a signature envelope into a copy: the reader accepts the entry,
        // the verifier must reject on policy (Wave 2 has no trust sources)
        Path signed = tmp.resolve("signed.njp");
        try (var zin = new java.util.zip.ZipFile(p.toFile());
             var zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(signed))) {
            var e = zin.entries();
            while (e.hasMoreElements()) {
                var ze = e.nextElement();
                ZipEntry ne = new ZipEntry(ze.getName());
                ne.setMethod(ZipEntry.STORED);
                byte[] bytes = zin.getInputStream(ze).readAllBytes();
                ne.setSize(bytes.length);
                java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                crc.update(bytes);
                ne.setCrc(crc.getValue());
                zos.putNextEntry(ne);
                zos.write(bytes);
                zos.closeEntry();
            }
            ZipEntry sig = new ZipEntry("META-INF/patch-signature.json");
            sig.setMethod(ZipEntry.STORED);
            byte[] env = "{\"algorithm\":\"Ed25519\"}".getBytes(StandardCharsets.UTF_8);
            sig.setSize(env.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(env);
            sig.setCrc(crc.getValue());
            zos.putNextEntry(sig);
            zos.write(env);
            zos.closeEntry();
        }
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new PatchVerifier().verify(signed));
        assertEquals(ArtifactPatchErrors.SIGNATURE_UNVERIFIED, e.getErrorCode());
    }

    @Test
    void inspectGroupsAndCounts() throws Exception {
        Path p = patch("i-base.jar", "i-target.jar", "i.njp");
        var report = new PatchVerifier().inspect(p, "extension");
        assertEquals(1, ((Map<?, ?>) report.get("ops")).get("replace"));
        assertEquals(1, ((Map<?, ?>) report.get("groups")).get("txt"));
        assertEquals(1, report.get("artifacts"));
        assertThrows(ArtifactPatchException.class, () -> new PatchVerifier().inspect(p, "bogus"));
    }

    @Test
    void tamperedBlobRejected() throws Exception {
        Path p = patch("t-base.jar", "t-target.jar", "t.njp");
        // tamper a blob byte in a copy — digest mismatch at read time
        Path bad = tmp.resolve("bad.njp");
        byte[] bytes = Files.readAllBytes(p);
        for (int i = bytes.length - 1; i > 0; i--)
            if (bytes[i] != 0) { bytes[i] ^= 0x55; break; }
        Files.write(bad, bytes);
        assertThrows(ArtifactPatchException.class, () -> new PatchVerifier().verify(bad));
    }
}
