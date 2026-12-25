package io.nop.artifactpatch.core.sign;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.digest.LogicalDigester;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Ed25519 detached signature generation/verification (design §8.3).
 * signedInput = UTF8("nop-artifact-patch-signature-v1") || 0x00 ||
 *               u32be(len(manifestBytes)) || manifestBytes ||
 *               canonicalJson(envelopeWithoutSignature).
 */
public final class PatchSigner {
    public static final String SIGNATURE_FORMAT = "nop-artifact-patch-signature";
    public static final String ALGORITHM = "Ed25519";
    public static final long SIGNATURE_VERSION = 1L;

    private PatchSigner() {
    }

    /** Builds the envelope without the signature field. */
    public static Map<String, Object> envelopeWithoutSignature(String keyId) {
        Map<String, Object> m = new TreeMap<>();
        m.put("algorithm", ALGORITHM);
        m.put("format", SIGNATURE_FORMAT);
        m.put("keyId", keyId);
        m.put("version", SIGNATURE_VERSION);
        return m;
    }

    /** Computes keyId = lowercaseHex(SHA-256(SPKI DER)). */
    public static String keyIdFromSpki(byte[] spkiDer) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return LogicalDigester.bytesToHex(md.digest(spkiDer));
    }

    /** Loads a public key from SPKI DER bytes. */
    public static PublicKey loadPublicKey(byte[] spkiDer) throws Exception {
        return KeyFactory.getInstance(ALGORITHM)
                .generatePublic(new X509EncodedKeySpec(spkiDer));
    }

    /** Loads a private key from PKCS#8 DER bytes. */
    public static PrivateKey loadPrivateKey(byte[] pkcs8Der) throws Exception {
        return KeyFactory.getInstance(ALGORITHM)
                .generatePrivate(new PKCS8EncodedKeySpec(pkcs8Der));
    }

    /**
     * Verifies the signature in {@code fullEnvelope} against the manifest bytes
     * using the provided public key.
     */
    public static boolean verify(byte[] manifestBytes, Map<String, Object> fullEnvelope,
            PublicKey pub) throws Exception {
        String sig = (String) fullEnvelope.get("signature");
        if (sig == null)
            return false;
        byte[] sigBytes = Base64.getDecoder().decode(sig);
        Signature verifier = Signature.getInstance(ALGORITHM);
        verifier.initVerify(pub);
        verifier.update(signedInput(manifestBytes, withoutSignature(fullEnvelope)));
        return verifier.verify(sigBytes);
    }

    /**
     * Signs manifestBytes with an explicitly provided key pair and returns
     * the full envelope (five-field §8.3 contract).
     */
    public static Map<String, Object> signWithKeyPair(byte[] manifestBytes,
            PrivateKey priv, PublicKey pub) throws Exception {
        byte[] pubEncoded = pub.getEncoded();
        String keyId = keyIdFromSpki(pubEncoded);
        Map<String, Object> envWithoutSig = envelopeWithoutSignature(keyId);
        Signature signer = Signature.getInstance(ALGORITHM);
        signer.initSign(priv);
        signer.update(signedInput(manifestBytes, envWithoutSig));
        byte[] signature = signer.sign();
        Map<String, Object> full = new TreeMap<>(envWithoutSig);
        full.put("signature", Base64.getEncoder().encodeToString(signature));
        return full;
    }

    /** Computes the signed input bytes (design §8.3). */
    public static byte[] signedInput(byte[] manifestBytes,
            Map<String, Object> envelopeWithoutSignature) {
        String domain = "nop-artifact-patch-signature-v1";
        byte[] domBytes = domain.getBytes(StandardCharsets.UTF_8);
        byte[] envCanonical = io.nop.artifactpatch.core.json.CanonicalJson.write(envelopeWithoutSignature);
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        b.writeBytes(domBytes);
        b.write(0x00);
        int len = manifestBytes.length;
        b.write((len >>> 24) & 0xff);
        b.write((len >>> 16) & 0xff);
        b.write((len >>> 8) & 0xff);
        b.write(len & 0xff);
        b.writeBytes(manifestBytes);
        b.writeBytes(envCanonical);
        return b.toByteArray();
    }

    /** Returns the envelope with the signature field removed. */
    public static Map<String, Object> withoutSignature(Map<String, Object> full) {
        Map<String, Object> m = new TreeMap<>(full);
        m.remove("signature");
        return m;
    }

    /** Extracts the keyId from a full envelope map. */
    public static String envelopeKeyId(Map<String, Object> fullEnvelope) {
        return (String) fullEnvelope.get("keyId");
    }

    /** Validates the envelope structure (§8.3 five-field contract). */
    public static void validateEnvelope(Map<String, Object> envelope) {
        for (String key : envelope.keySet())
            if (!List.of("algorithm", "format", "keyId", "signature", "version").contains(key))
                throw new ArtifactPatchException(ArtifactPatchErrors.SIGNATURE_ENVELOPE,
                        "unknown envelope field").param("field", key);
        if (!ALGORITHM.equals(envelope.get("algorithm")))
            throw new ArtifactPatchException(ArtifactPatchErrors.SIGNATURE_ALGORITHM,
                    "algorithm must be Ed25519");
        if (!SIGNATURE_FORMAT.equals(envelope.get("format")))
            throw new ArtifactPatchException(ArtifactPatchErrors.SIGNATURE_ENVELOPE,
                    "format mismatch");
        if (!Long.valueOf(SIGNATURE_VERSION).equals(envelope.get("version")))
            throw new ArtifactPatchException(ArtifactPatchErrors.SIGNATURE_ENVELOPE,
                    "version mismatch");
    }
}
