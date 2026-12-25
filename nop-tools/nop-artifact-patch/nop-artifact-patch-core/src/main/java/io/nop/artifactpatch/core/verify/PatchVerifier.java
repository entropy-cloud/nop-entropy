package io.nop.artifactpatch.core.verify;

import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.sign.TrustPolicy;

import java.nio.file.Path;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only patch verification (design §8.3/§9.1). Trust decisions go through
 * the single TrustPolicy implementation point (design §8.3 judgment table).
 */
public final class PatchVerifier {
    public record VerifyOptions(List<PublicKey> verifyKeys, String expectSetDigest,
            String expectManifestDigest, boolean requireSignature, boolean trustPatch) {
        public static VerifyOptions defaults() {
            return new VerifyOptions(List.of(), null, null, false, false);
        }
    }

    public record VerifyReport(boolean ok, String manifestDigest,
            List<Map<String, Object>> warnings) {
    }

    private final VerifyOptions options;

    public PatchVerifier() {
        this(VerifyOptions.defaults());
    }

    public PatchVerifier(VerifyOptions options) {
        this.options = options;
    }

    public VerifyReport verify(Path patch) {
        try (ArtifactPatchContainerReader.PatchContainer c =
                new ArtifactPatchContainerReader().read(patch)) {
            return verifyLocked(c);
        }
    }

    private VerifyReport verifyLocked(ArtifactPatchContainerReader.PatchContainer c) {
        List<Map<String, Object>> warnings = new ArrayList<>();

        // TrustPolicy §8.3 judgment table (single implementation point)
        boolean hasSignature = c.signatureBytes() != null;
        var input = new TrustPolicy.Input(hasSignature,
                hasSignature ? parseEnvelope(c.signatureBytes()) : null,
                options.verifyKeys(), options.expectSetDigest(),
                options.expectManifestDigest(), options.requireSignature(),
                options.trustPatch(), false);
        var decision = TrustPolicy.evaluate(input,
                sha(c.manifestBytes()), c.manifest().targetSet().digest());

        switch (decision.decision()) {
            case UNTRUSTED -> throw new ArtifactPatchException(decision.code(),
                    decision.message());
            case VERIFIED -> warnings.add(warning("NJP-SIGNATURE-VERIFIED",
                    "patch signature verified"));
            case PINNED -> warnings.add(warning("NJP-PINNED",
                    "patch content pinned by expected digest"));
            case UNSIGNED_OK -> warnings.add(warning("NJP-UNSIGNED-PATCH",
                    decision.message() != null ? decision.message()
                            : "patch carries no signature"));
        }

        String manifestDigest = sha(c.manifestBytes());
        return new VerifyReport(true, manifestDigest, warnings);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseEnvelope(byte[] sigBytes) {
        return (Map<String, Object>) io.nop.artifactpatch.core.json.CanonicalJson.parse(sigBytes);
    }

    private static String sha(byte[] data) {
        return io.nop.artifactpatch.core.digest.LogicalDigester.bytesToHex(io.nop.artifactpatch.core.digest.LogicalDigester.sha256().digest(data));
    }

    private static Map<String, Object> warning(String code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("message", message);
        return m;
    }

    /** Inspect report: manifest/artifact/ops statistics with a grouping key. */
    public Map<String, Object> inspect(Path patch, String groupBy) {
        if (!List.of("artifact", "extension", "nop-layer").contains(groupBy))
            throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                    "invalid group-by").param("groupBy", groupBy);
        try (ArtifactPatchContainerReader.PatchContainer c =
                new ArtifactPatchContainerReader().read(patch)) {
            return inspectLocked(c, groupBy);
        }
    }

    private Map<String, Object> inspectLocked(ArtifactPatchContainerReader.PatchContainer c,
            String groupBy) {
        var manifest = c.manifest();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("formatVersion", manifest.formatVersion());
        out.put("writerProfile", manifest.writerProfile());
        out.put("artifacts", manifest.artifacts().size());
        out.put("blobs", manifest.blobs().size());
        int add = 0, remove = 0, replace = 0, nested = 0, replaceAll = 0;
        Map<String, Integer> groups = new LinkedHashMap<>();
        for (var a : manifest.artifacts())
            for (var op : a.ops()) {
                switch (op.op()) {
                    case "add" -> add++;
                    case "remove" -> remove++;
                    case "replace" -> replace++;
                    case "nested" -> nested++;
                    case "replace-all" -> replaceAll++;
                    default -> throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                            "unknown op").param("op", op.op());
                }
                String key = groupKey(op, groupBy);
                groups.merge(key, 1, Integer::sum);
            }
        out.put("ops", Map.of("add", add, "remove", remove, "replace", replace,
                "nested", nested, "replace-all", replaceAll));
        out.put("groups", groups);
        return out;
    }

    private String groupKey(io.nop.artifactpatch.core.manifest.Op op, String groupBy) {
        if ("artifact".equals(groupBy))
            return op.artifactId() != null ? op.artifactId() : "root";
        String path = op.path() != null ? op.path() : "";
        if ("extension".equals(groupBy)) {
            int dot = path.lastIndexOf('.');
            return dot < 0 ? "(none)" : path.substring(dot + 1);
        }
        String first = path.contains("/") ? path.substring(0, path.indexOf('/')) : path;
        return switch (first) {
            case "_vfs", "_delta", "_gen" -> first;
            default -> "(none)";
        };
    }
}
