package io.nop.artifactpatch.core.sign;

import io.nop.artifactpatch.core.ArtifactPatchException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Wave 4 trust judgment table tests (roadmap WI36/WI39 subset). */
class TrustPolicyTest {
    @Test
    void signAndVerifyRoundTrip() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        var kp = kpg.generateKeyPair();
        byte[] manifest = "test-manifest".getBytes(StandardCharsets.UTF_8);
        var envelope = PatchSigner.signWithKeyPair(manifest, kp.getPrivate(), kp.getPublic());
        assertTrue(PatchSigner.verify(manifest, envelope, kp.getPublic()));
        // tampered manifest must fail
        assertFalse(PatchSigner.verify("tampered".getBytes(StandardCharsets.UTF_8),
                envelope, kp.getPublic()));
    }

    @Test
    void envelopeStructureValidation() {
        var env = PatchSigner.envelopeWithoutSignature("aa");
        PatchSigner.validateEnvelope(env); // no signature field is OK for structure check
        env.put("bogus", 1L);
        assertThrows(ArtifactPatchException.class, () -> PatchSigner.validateEnvelope(env));
    }

    @Test
    void keyIdConsistency() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        var kp = kpg.generateKeyPair();
        byte[] spki = kp.getPublic().getEncoded();
        String keyId = PatchSigner.keyIdFromSpki(spki);
        assertEquals(64, keyId.length());
        assertTrue(keyId.matches("[0-9a-f]{64}"));
    }
}
