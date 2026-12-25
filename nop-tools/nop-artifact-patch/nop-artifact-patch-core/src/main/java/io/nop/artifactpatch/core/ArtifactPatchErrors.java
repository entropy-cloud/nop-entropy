package io.nop.artifactpatch.core;

/**
 * Stable {@code NAP-*} error codes (design §9.4 coarse exit codes; §8.3/§8.4/§4
 * per-failure codes). This class is the code-level SSOT; the human-readable
 * registry lives in the design doc's error-code table and the two must be
 * kept in sync (plan 2663/2664: codes first defined here are provisional
 * until backfilled into the design doc, which is done in the same change).
 *
 * Exit-code mapping (CLI layer): 1 = validation/run failure, 2 = usage,
 * 3 = recovery required, 4 = policy rejection.
 */
public final class ArtifactPatchErrors {
    private ArtifactPatchErrors() {
    }

    // --- entry / container intake (§3.3) ---
    /** Entry name is not a valid Unicode scalar / cannot round-trip UTF-8. */
    public static final String ENTRY_NAME_INVALID = "NAP-ENTRY-NAME-INVALID";
    /** Unsafe entry path: NUL, leading '/', backslash, '.'/'..' segment, trailing '/'. */
    public static final String ENTRY_PATH_UNSAFE = "NAP-ENTRY-PATH-UNSAFE";
    /** Duplicate entry name in a jar or in the patch container. */
    public static final String ENTRY_DUPLICATE = "NAP-ENTRY-DUPLICATE";
    /** Nested jar cannot be parsed as a zip/jar container. */
    public static final String NESTED_INVALID = "NAP-NESTED-INVALID";

    // --- limits (§8.4) ---
    /** Nesting depth over 4. */
    public static final String LIMIT_DEPTH = "NAP-LIMIT-DEPTH";
    /** JSON nesting over 64. */
    public static final String LIMIT_DEPTH_JSON = "NAP-LIMIT-DEPTH-JSON";
    /** Single entry / blob uncompressed size over 1 GiB. */
    public static final String LIMIT_ENTRY_SIZE = "NAP-LIMIT-ENTRY-SIZE";
    /** Total uncompressed size over budget (blob total 16 GiB / patch 8 GiB). */
    public static final String LIMIT_TOTAL_SIZE = "NAP-LIMIT-TOTAL-SIZE";
    /** Compression ratio over 1000:1 (zip bomb). */
    public static final String LIMIT_RATIO = "NAP-LIMIT-RATIO";
    /** Entry count over 200,000 / artifact count / op count budget. */
    public static final String LIMIT_ENTRY_COUNT = "NAP-LIMIT-ENTRY-COUNT";
    /** Entry path over 4096 bytes. */
    public static final String LIMIT_PATH = "NAP-LIMIT-PATH";
    /** Manifest over 32 MiB. */
    public static final String LIMIT_MANIFEST = "NAP-LIMIT-MANIFEST";
    /** Patch container over 8 GiB. */
    public static final String LIMIT_PATCH = "NAP-LIMIT-PATCH";
    /** Created patch not significantly smaller than target (§6.5, default reject). */
    public static final String LIMIT_PATCH_GROWTH = "NAP-LIMIT-PATCH-GROWTH";

    // --- canonical JSON / schema (§4.2, §4.6) ---
    /** Duplicate key in a JSON object. */
    public static final String JSON_DUPLICATE_KEY = "NAP-JSON-DUPLICATE-KEY";
    /** Non-integer number, exponent form, or out-of-64-bit-range integer. */
    public static final String JSON_NUMBER = "NAP-JSON-NUMBER";
    /** Malformed JSON (syntax, trailing content, invalid UTF-8, bad escape). */
    public static final String JSON_INVALID = "NAP-JSON-INVALID";
    /** Unknown field outside the root-level {@code x-} exception. */
    public static final String SCHEMA_UNKNOWN_FIELD = "NAP-SCHEMA-UNKNOWN-FIELD";
    /** Manifest violates its schema (types, required fields, discriminated ops). */
    public static final String SCHEMA_INVALID = "NAP-SCHEMA-INVALID";

    // --- manifest invariants (§4.3) ---
    /** Tree / mapping / empty-ops invariants 1, 2, 7 violated. */
    public static final String MANIFEST_INVARIANT = "NAP-MANIFEST-INVARIANT";
    /** Hex field not exactly 64 lowercase hex chars. */
    public static final String HEX_INVALID = "NAP-HEX-INVALID";

    // --- path ownership (§4.3 invariant 2 tail, §7.3) ---
    /** Two top-level artifact paths collide (exact or case-folded). */
    public static final String PATH_COLLISION = "NAP-PATH-COLLISION";
    /** Top-level path enters the reserved `.nop-artifact-patch` control plane. */
    public static final String PATH_RESERVED = "NAP-PATH-RESERVED";
    /** Artifact path equals another artifact's managed sidecar path. */
    public static final String PATH_OWNERSHIP_CONFLICT = "NAP-PATH-OWNERSHIP-CONFLICT";

    // --- blobs (§4.5) ---
    /** A required payload blob is not in the package. */
    public static final String BLOB_MISSING = "NAP-BLOB-MISSING";
    /** A blob in the package is referenced by no add/replace/replace-all op. */
    public static final String BLOB_ORPHAN = "NAP-BLOB-ORPHAN";
    /** Blob bytes do not match their addressed digest. */
    public static final String BLOB_DIGEST_MISMATCH = "NAP-BLOB-DIGEST-MISMATCH";
    /** Blob actual length differs from manifest-declared size. */
    public static final String BLOB_SIZE_MISMATCH = "NAP-BLOB-SIZE-MISMATCH";

    // --- base/target verification (§3.5) ---
    /** Exact mode: actual base bytes differ from declared base.raw. */
    public static final String BASE_REBUILT = "NAP-BASE-REBUILT";
    /** Exact mode: replayed target.raw differs from actual output bytes. */
    public static final String TARGET_RAW_MISMATCH = "NAP-TARGET-RAW-MISMATCH";
    /** writerProfile unknown or not provided by this implementation. */
    public static final String WRITER_UNVERIFIABLE = "NAP-WRITER-UNVERIFIABLE";
    /** Logical container digest mismatch. */
    public static final String DIGEST_MISMATCH = "NAP-DIGEST-MISMATCH";
    /** Logical match but raw differs (warning-grade in logical mode). */
    public static final String RAW_DIGEST_MISMATCH = "NAP-RAW-DIGEST-MISMATCH";

    // --- output / destination (§6.1, §7.3) ---
    /** Output path exists without --force. */
    public static final String OUTPUT_EXISTS = "NAP-OUTPUT-EXISTS";
    /** Unrecoverable filesystem/IO failure (read/write/move). */
    public static final String IO_FAILED = "NAP-IO-FAILED";
    /** Destination apply.lock is held by another run. */
    public static final String DEST_LOCKED = "NAP-DEST-LOCKED";
    /** In-place target is exclusively opened by another process. */
    public static final String TARGET_LOCKED = "NAP-TARGET-LOCKED";
    /** Target is the running tool's own code source. */
    public static final String SELF_PATCH = "NAP-SELF-PATCH";

    // --- journal / recovery (§7.5, §7.6) ---
    /** Journal failed its invariants (resource list, preSnapshot, checksum). */
    public static final String JOURNAL_INVALID = "NAP-JOURNAL-INVALID";
    /** Actual file state contradicts the journal; evidence kept, exit 3. */
    public static final String RECOVERY_CONFLICT = "NAP-RECOVERY-CONFLICT";
    /** Recovery could not reach a consistent terminal state (IO). */
    public static final String RECOVERY_IO = "NAP-RECOVERY-IO";

    // --- merge (§12) ---
    /** Input patch neither matches base nor target for an artifact. */
    public static final String MERGE_CONFLICT = "NAP-MERGE-CONFLICT";
    /** id/path mapping conflict between workspace and inputs. */
    public static final String MERGE_MAPPING_CONFLICT = "NAP-MERGE-MAPPING-CONFLICT";
    /** Strategy config forced an operation that is not allowed (design §6.4). */
    public static final String POLICY_VIOLATION = "NAP-POLICY-VIOLATION";
    /** Strategy config is malformed or has unknown fields (design §6.4). */
    public static final String STRATEGY_INVALID = "NAP-STRATEGY-INVALID";

    // --- layout (§5.2, §5.3, §5.5) ---
    /** classpath.idx slot inheritance / addition ambiguous. */
    public static final String CLASSPATH_AMBIGUOUS = "NAP-CLASSPATH-AMBIGUOUS";
    /** layers.idx ownership for an added path ambiguous. */
    public static final String LAYERS_AMBIGUOUS = "NAP-LAYERS-AMBIGUOUS";
    /** Layout validation failed or layout variant unsupported (fail-closed). */
    public static final String LAYOUT_INVALID = "NAP-LAYOUT-INVALID";

    // --- signatures / trust (§8.3) ---
    /** Signature verification failed (bytes). */
    public static final String SIGNATURE_INVALID = "NAP-SIGNATURE-INVALID";
    /** keyId of provided public key does not match the envelope. */
    public static final String SIGNATURE_KEY_ID = "NAP-SIGNATURE-KEY-ID";
    /** Signature present but no verifiable public key provided (default deny). */
    public static final String SIGNATURE_UNVERIFIED = "NAP-SIGNATURE-UNVERIFIED";
    /** Envelope algorithm is not exactly Ed25519. */
    public static final String SIGNATURE_ALGORITHM = "NAP-SIGNATURE-ALGORITHM";
    /** Envelope structure violates the five-field contract. */
    public static final String SIGNATURE_ENVELOPE = "NAP-SIGNATURE-ENVELOPE";
    /** Unsigned and unpinned patch used where trust is required. */
    public static final String UNTRUSTED_PATCH = "NAP-UNTRUSTED-PATCH";
    /** Pinned digest (--expect-*) does not match. */
    public static final String EXPECT_DIGEST_MISMATCH = "NAP-EXPECT-DIGEST-MISMATCH";

    // --- jar signatures as content (§5.6) ---
    /** Target's jar signature broken by the diff without explicit strip. */
    public static final String SIGNATURE_BROKEN = "NAP-SIGNATURE-BROKEN";

    // --- information-grade report codes (warnings, not rejections) ---
    /** Replay output raw differs from the input target file's raw (§6.6, informational). */
    public static final String RAW_NOT_INPUT = "NAP-RAW-NOT-INPUT";
}
