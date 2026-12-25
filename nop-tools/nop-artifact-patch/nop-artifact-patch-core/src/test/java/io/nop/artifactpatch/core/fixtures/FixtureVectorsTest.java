package io.nop.artifactpatch.core.fixtures;

import io.nop.artifactpatch.core.json.CanonicalJson;
import io.nop.artifactpatch.core.manifest.ManifestParser;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shared fixture suite: committed legal fixture + canonical/manifest-digest +
 * Ed25519 signature vectors must verify byte-exactly (design §10.4-5).
 * Vectors were generated one-shot by _tmp/jar-patch-samples/genvectors.java;
 * both DER keys are committed test-only assets.
 */
public class FixtureVectorsTest {
    private static byte[] res(String path) throws Exception {
        try (InputStream in = FixtureVectorsTest.class
                .getResourceAsStream("/fixtures/" + path)) {
            if (in == null)
                throw new IllegalStateException("missing fixture: " + path);
            return in.readAllBytes();
        }
    }

    @Test
    void emptyDiffFixtureParsesAndDigestMatches() throws Exception {
        byte[] manifestBytes = res("ok/empty-diff/manifest.json");
        byte[] declared = res("ok/empty-diff/manifest.sha256");
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        assertEquals(new String(declared, StandardCharsets.UTF_8),
                io.nop.artifactpatch.core.digest.LogicalDigester.bytesToHex(md.digest(manifestBytes)));
        PatchManifestParse(manifestBytes);
    }

    private static void PatchManifestParse(byte[] bytes) {
        ManifestParser.parse(bytes);
    }

    @Test
    void setDigestVectorMatches() throws Exception {
        byte[] declared = res("vectors/set-digest.sha256");
        String recomputed = io.nop.artifactpatch.core.digest.LogicalDigester.setDigest(List.of(
                new io.nop.artifactpatch.core.digest.LogicalDigester.SetMember(
                        "root", "app.jar", "jar", "plain", "a".repeat(64))));
        assertEquals(new String(declared, StandardCharsets.UTF_8), recomputed);
    }

    @Test
    void ed25519SignatureVectorVerifies() throws Exception {
        byte[] manifestBytes = res("ok/empty-diff/manifest.json");
        byte[] envelopeBytes = res("vectors/signature-envelope.json");
        byte[] signedInputDigest = res("vectors/signed-input.sha256");

        // reconstruct signedInput: domain || 0x00 || u32be(len) || manifest || envCanonical
        Map<String, Object> envelope = (Map<String, Object>) CanonicalJson.parse(envelopeBytes);
        assertTrue(envelope.containsKey("signature"));
        envelope.remove("signature");
        byte[] envCanonical = CanonicalJson.write(envelope);
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        b.write("nop-artifact-patch-signature-v1".getBytes(StandardCharsets.UTF_8));
        b.write(0x00);
        int len = manifestBytes.length;
        b.write((len >>> 24) & 0xff);
        b.write((len >>> 16) & 0xff);
        b.write((len >>> 8) & 0xff);
        b.write(len & 0xff);
        b.write(manifestBytes);
        b.write(envCanonical);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        assertEquals(new String(signedInputDigest, StandardCharsets.UTF_8),
                io.nop.artifactpatch.core.digest.LogicalDigester.bytesToHex(md.digest(b.toByteArray())));

        // verify the signature against the committed SPKI public key
        Map<String, Object> full = (Map<String, Object>) CanonicalJson.parse(envelopeBytes);
        java.util.Base64.Decoder b64 = java.util.Base64.getDecoder();
        byte[] signature = b64.decode((String) full.get("signature"));
        assertEquals(64, signature.length);
        byte[] spki = res("vectors/test-public-key-spki.der");
        PublicKey pub = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(spki));
        byte[] keyId = MessageDigest.getInstance("SHA-256").digest(spki);
        assertEquals(((String) full.get("keyId")),
                io.nop.artifactpatch.core.digest.LogicalDigester.bytesToHex(keyId));
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(pub);
        verifier.update(b.toByteArray());
        assertTrue(verifier.verify(signature));
    }
}
