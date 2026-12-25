package io.nop.artifactpatch.core.sign;

import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.ArtifactPatchErrors;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 4 trust judgment table matrix tests (roadmap WI39).
 * Each test exercises one row of the §8.3 trust table.
 */
class Wave4TrustMatrixTest {
    static byte[] manifest = "test-manifest-bytes".getBytes(StandardCharsets.UTF_8);

    static KeyPair validPair() throws Exception {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    @Test
    void row1SignedWithKeyVerifies() throws Exception {
        var kp = validPair();
        var env = PatchSigner.signWithKeyPair(manifest, kp.getPrivate(), kp.getPublic());
        assertTrue(PatchSigner.verify(manifest, env, kp.getPublic()));
    }

    @Test
    void row1SignedTamperedManifestFails() throws Exception {
        var kp = validPair();
        var env = PatchSigner.signWithKeyPair(manifest, kp.getPrivate(), kp.getPublic());
        assertFalse(PatchSigner.verify("tampered".getBytes(StandardCharsets.UTF_8),
                env, kp.getPublic()));
    }

    @Test
    void row2SignedNoKeyThrowsUnverified() {
        // TrustPolicy row 2: signed + no verify key → SIGNATURE_UNVERIFIED
        var input = new TrustPolicy.Input(
                true, Map.of("algorithm", "Ed25519"),
                java.util.List.of(), // no verify keys
                null, null, false, false, false);
        var result = TrustPolicy.evaluate(input, "md", "tsd");
        assertEquals(TrustPolicy.Decision.UNTRUSTED, result.decision());
        assertEquals(ArtifactPatchErrors.SIGNATURE_UNVERIFIED, result.code());
    }

    @Test
    void row3UnsignedNoPinningOutputAllowed() {
        var input = new TrustPolicy.Input(
                false, null, java.util.List.of(), null, null, false, false, false);
        var result = TrustPolicy.evaluate(input, "md", "tsd");
        assertEquals(TrustPolicy.Decision.UNSIGNED_OK, result.decision());
    }

    @Test
    void row3UnsignedNoPinningInPlaceRejected() {
        var input = new TrustPolicy.Input(
                false, null, java.util.List.of(), null, null, false, false, true);
        var result = TrustPolicy.evaluate(input, "md", "tsd");
        assertEquals(TrustPolicy.Decision.UNTRUSTED, result.decision());
        assertEquals(ArtifactPatchErrors.UNTRUSTED_PATCH, result.code());
    }

    @Test
    void row4UnsignedWithPinningAllowed() {
        var input = new TrustPolicy.Input(
                false, null, java.util.List.of(), "tsd", null, false, false, true);
        var result = TrustPolicy.evaluate(input, "tsd", "tsd");
        assertEquals(TrustPolicy.Decision.PINNED, result.decision());
    }

    @Test
    void row4PinningMismatchRejected() {
        var input = new TrustPolicy.Input(
                false, null, java.util.List.of(), "expected-digest", null, false, false, true);
        var result = TrustPolicy.evaluate(input, "actual-digest", "tsd");
        assertEquals(TrustPolicy.Decision.UNTRUSTED, result.decision());
        assertEquals(ArtifactPatchErrors.EXPECT_DIGEST_MISMATCH, result.code());
    }

    @Test
    void requireSignatureUnsignedRejected() {
        var input = new TrustPolicy.Input(
                false, null, java.util.List.of(), null, null, true, false, false);
        var result = TrustPolicy.evaluate(input, "md", "tsd");
        assertEquals(TrustPolicy.Decision.UNTRUSTED, result.decision());
    }

    @Test
    void trustPatchBypassesRow2() {
        var input = new TrustPolicy.Input(
                true, Map.of("algorithm", "Ed25519"),
                java.util.List.of(), null, null, false, true, false);
        var result = TrustPolicy.evaluate(input, "md", "tsd");
        assertEquals(TrustPolicy.Decision.UNSIGNED_OK, result.decision());
    }

    @Test
    void envelopeKeyIdMismatchDetected() throws Exception {
        var kp1 = validPair();
        var kp2 = validPair();
        var env = PatchSigner.signWithKeyPair(manifest, kp1.getPrivate(), kp1.getPublic());
        // verify with wrong key → signature verification fails
        assertFalse(PatchSigner.verify(manifest, env, kp2.getPublic()));
        // keyId mismatch is detectable
        String keyId1 = PatchSigner.envelopeKeyId(env);
        String keyId2 = PatchSigner.keyIdFromSpki(kp2.getPublic().getEncoded());
        assertFalse(keyId1.equals(keyId2));
    }

}
