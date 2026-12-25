package io.nop.artifactpatch.core.sign;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;

import java.security.PublicKey;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Trust policy judgment table (design §8.3). Single implementation point for
 * all trust decisions — PatchVerifier and PatchApplier pre-checks both call
 * into this class to avoid divergent trust logic.
 */
public final class TrustPolicy {
    public enum Decision { VERIFIED, PINNED, UNSIGNED_OK, UNTRUSTED }

    /** Trust evaluation input. */
    public record Input(boolean hasSignature, Map<String, Object> envelope,
            List<PublicKey> verifyKeys, String expectSetDigest, String expectManifestDigest,
            boolean requireSignature, boolean trustPatch, boolean inPlace) {
    }

    /** Trust evaluation result. */
    public record Output(Decision decision, String code, String message) {
    }

    private TrustPolicy() {
    }

    /**
     * Evaluates the trust judgment table (§8.3, four rows).
     *
     * @param manifestDigest SHA-256 of the canonical manifest bytes (for pinning)
     * @param targetSetDigest targetSet digest from the manifest (for pinning)
     */
    public static Output evaluate(Input input, String manifestDigest, String targetSetDigest) {
        boolean hasPinning = input.expectSetDigest() != null
                || input.expectManifestDigest() != null;

        if (input.hasSignature()) {
            // Row 1: signed + key provided → must verify
            if (!input.verifyKeys().isEmpty())
                return new Output(Decision.VERIFIED, null, null);
            // Row 2: signed + no key → reject unless --trust-patch
            if (input.trustPatch())
                return new Output(Decision.UNSIGNED_OK, null,
                        "signed patch with --trust-patch; signature not verified");
            return new Output(Decision.UNTRUSTED,
                    ArtifactPatchErrors.SIGNATURE_UNVERIFIED,
                    "signed patch but no verify key provided");
        }

        // Row 3: unsigned + pinning → allowed
        if (hasPinning) {
            if (input.expectSetDigest() != null && !input.expectSetDigest().equals(targetSetDigest))
                return new Output(Decision.UNTRUSTED,
                        ArtifactPatchErrors.EXPECT_DIGEST_MISMATCH,
                        "expected-set-digest mismatch");
            return new Output(Decision.PINNED, null, null);
        }

        // Row 4: unsigned + no pinning
        if (input.requireSignature())
            return new Output(Decision.UNTRUSTED,
                    ArtifactPatchErrors.SIGNATURE_UNVERIFIED,
                    "unsigned patch with --require-signature");
        if (input.inPlace())
            return new Output(Decision.UNTRUSTED,
                    ArtifactPatchErrors.UNTRUSTED_PATCH,
                    "unsigned and unpinned patch for in-place apply");
        return new Output(Decision.UNSIGNED_OK, null,
                "unsigned patch; content pinned only by manifest digests");
    }
}
