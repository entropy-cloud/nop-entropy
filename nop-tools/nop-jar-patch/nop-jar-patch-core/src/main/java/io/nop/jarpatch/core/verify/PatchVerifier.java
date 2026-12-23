package io.nop.jarpatch.core.verify;

import io.nop.jarpatch.core.JarPatchErrors;
import io.nop.jarpatch.core.JarPatchException;
import io.nop.jarpatch.core.container.JarPatchContainerReader;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only patch verification (design §8.3/§9.1). Wave 2 trust surface: no
 * trust sources can be configured, so a signature envelope is always a policy
 * rejection; an unsigned patch verifies with an explicit warning.
 */
public final class PatchVerifier {
    public record VerifyReport(boolean ok, String manifestDigest,
            List<Map<String, Object>> warnings) {
    }

    public VerifyReport verify(Path patch) {
        JarPatchContainerReader.PatchContainer c = new JarPatchContainerReader().read(patch);
        List<Map<String, Object>> warnings = new ArrayList<>();
        if (c.signatureBytes() != null)
            // Wave 2 has no key source (PatchSigner is Wave 4): policy rejection 4
            throw new JarPatchException(JarPatchErrors.SIGNATURE_UNVERIFIED,
                    "signed patch without a configured trust source")
                    .param("policy", "wave2-no-trust-sources");
        warnings.add(warning("NJP-UNSIGNED-PATCH",
                "patch carries no signature; content is pinned only by its digests"));
        String digest = io.nop.jarpatch.core.digest.LogicalDigester.bytesToHex(
                io.nop.jarpatch.core.digest.LogicalDigester.sha256()
                        .digest(c.manifestBytes()));
        return new VerifyReport(true, digest, warnings);
    }

    /** Inspect report: manifest/artifact/ops statistics with a grouping key. */
    public Map<String, Object> inspect(Path patch, String groupBy) {
        if (!List.of("artifact", "extension", "nop-layer").contains(groupBy))
            throw new JarPatchException(JarPatchErrors.SCHEMA_INVALID,
                    "invalid group-by").param("groupBy", groupBy);
        JarPatchContainerReader.PatchContainer c = new JarPatchContainerReader().read(patch);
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
                    default -> throw new JarPatchException(JarPatchErrors.SCHEMA_INVALID,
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

    private String groupKey(io.nop.jarpatch.core.manifest.Op op, String groupBy) {
        if ("artifact".equals(groupBy))
            return op.artifactId() != null ? op.artifactId() : "root";
        String path = op.path() != null ? op.path() : "";
        if ("extension".equals(groupBy)) {
            int dot = path.lastIndexOf('.');
            return dot < 0 ? "(none)" : path.substring(dot + 1);
        }
        // nop-layer: first segment decides _vfs/_delta/_gen
        String first = path.contains("/") ? path.substring(0, path.indexOf('/')) : path;
        return switch (first) {
            case "_vfs", "_delta", "_gen" -> first;
            default -> "(none)";
        };
    }

    private static Map<String, Object> warning(String code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("message", message);
        return m;
    }
}
