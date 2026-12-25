package io.nop.artifactpatch.core.manifest;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.json.CanonicalJson;
import io.nop.artifactpatch.core.scanner.ContainerView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Parses and validates a patch manifest against the design §4.3 schema and
 * invariants. Wave 1 scope: schema/types/hex, invariants 1, 2, 5, 6, 7, and
 * the manifest-side half of invariant 4 (blob key ↔ op cross-reference);
 * content-level checks (against actual container bytes) belong to Wave 2.
 */
public final class ManifestParser {
    private static final Pattern HEX64 = Pattern.compile("^[0-9a-f]{64}$");
    private static final Set<String> LAYOUTS =
            Set.of("plain", "spring-boot-jar", "spring-boot-war", "unknown");
    private static final Set<String> TOP_FIELDS = Set.of(
            "format", "formatVersion", "digestAlgorithm", "logicalModel", "writerProfile",
            "baseSet", "targetSet", "artifacts", "blobs");
    private static final Set<String> ARTIFACT_FIELDS = Set.of(
            "id", "path", "kind", "baseLayout", "targetLayout", "parent", "entryPath",
            "base", "target", "ops");
    private static final Set<String> REF_FIELDS = Set.of("raw", "logical");
    /** Managed sidecar suffixes any artifact may own for its final path (§7.3). */
    private static final Set<String> SIDECAR_SUFFIXES = Set.of(".sha256", ".sha1", ".md5");
    private ManifestParser() {
    }

    /** Parses canonical manifest bytes into a validated {@link PatchManifest}. */
    public static PatchManifest parse(byte[] canonicalBytes) {
        Object rootObj = CanonicalJson.parse(canonicalBytes);
        if (!(rootObj instanceof Map<?, ?> raw))
            throw inv("manifest root must be an object");
        return parse((Map<String, Object>) raw);
    }

    /** Validates an already-parsed canonical object tree. */
    @SuppressWarnings("unchecked")
    public static PatchManifest parse(Map<String, Object> root) {
        // schema: top-level fields, unknown-field policy (only root x- allowed)
        for (String key : root.keySet())
            if (!TOP_FIELDS.contains(key) && !key.startsWith("x-"))
                throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_UNKNOWN_FIELD,
                        "unknown manifest field").param("field", key);
        // §4.6: reader accepts the current format name plus the legacy
        // "nop-jar-patch" name (read-only compat, plan 2670 Phase 2); any
        // other name fails closed with SCHEMA-INVALID — no silent fallback.
        String format = stringField(root, "format");
        if (!PatchManifest.READ_FORMATS.contains(format))
            throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                    "unsupported format").param("format", format);
        expect(root, "digestAlgorithm", PatchManifest.DIGEST_ALGORITHM);
        long version = intField(root, "formatVersion");
        if (version < PatchManifest.MIN_READ_VERSION
                || version > PatchManifest.MAX_READ_VERSION)
            throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                    "unsupported formatVersion").param("version", version);
        // §4.6: reader accepts logicalModel v1 and v2, fail-closed otherwise;
        // write-out is v2 since the Wave 10 rename (plan 2670 Phase 2)
        String logicalModel = stringField(root, "logicalModel");
        if (!PatchManifest.LOGICAL_MODELS.contains(logicalModel))
            throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                    "unsupported logicalModel").param("logicalModel", logicalModel);
        String writerProfile = stringField(root, "writerProfile");

        PatchManifest.SetDigest baseSet = setDigest((Map<String, Object>) root.get("baseSet"));
        PatchManifest.SetDigest targetSet = setDigest((Map<String, Object>) root.get("targetSet"));

        // artifacts
        if (!(root.get("artifacts") instanceof List<?> artList))
            throw inv("artifacts must be an array");
        List<Artifact> artifacts = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (Object o : artList)
            artifacts.add(artifact((Map<String, Object>) o, ids, (int) version));

        // blobs: lowercase hex64 keys, non-negative sizes
        if (!(root.get("blobs") instanceof Map<?, ?> blobRaw))
            throw inv("blobs must be an object");
        Map<String, Long> blobs = new LinkedHashMap<>();
        for (var e : ((Map<String, Object>) blobRaw).entrySet()) {
            requireHex(e.getKey(), "blobs key");
            Object size = e.getValue();
            if (!(size instanceof Long l) || l < 0)
                throw inv("blob size must be a non-negative integer").param("blob", e.getKey());
            blobs.put(e.getKey(), l);
        }

        PatchManifest manifest = new PatchManifest((int) version, writerProfile,
                baseSet, targetSet, List.copyOf(artifacts), blobs,
                (Map<String, Object>) root);

        validate(manifest);
        return manifest;
    }

    // ===== invariants (§4.3) =====

    private static void validate(PatchManifest m) {
        Map<String, Artifact> byId = new LinkedHashMap<>();
        for (Artifact a : m.artifacts()) {
            if (byId.put(a.id(), a) != null)
                throw inv("duplicate artifact id").param("id", a.id());
            byId.put(a.id(), a);
        }

        // invariant 1: root shapes, tree, child listing rules
        List<Artifact> topLevel = new ArrayList<>();
        for (Artifact a : m.artifacts()) {
            if (a.isRoot()) {
                if (a.entryPath() != null)
                    throw inv("root artifact must have null entryPath").param("id", a.id());
                topLevel.add(a);
            } else {
                if (a.parent() == null || a.entryPath() == null || a.entryPath().isEmpty())
                    throw inv("non-root artifact needs parent and non-empty entryPath")
                            .param("id", a.id());
                Artifact parent = byId.get(a.parent());
                if (parent == null)
                    throw inv("parent id not present in artifacts").param("id", a.id());
            }
        }
        // cycle check over parent chain
        for (Artifact a : m.artifacts()) {
            Set<String> seen = new HashSet<>();
            Artifact cur = a;
            while (cur != null && !cur.isRoot()) {
                if (!seen.add(cur.id()))
                    throw inv("artifact parent cycle").param("id", a.id());
                cur = byId.get(cur.parent());
            }
        }
        // every non-root artifact is referenced by exactly one nested op of its parent
        Map<String, List<Op>> nestedByParent = new LinkedHashMap<>();
        for (Artifact a : m.artifacts()) {
            for (Op op : a.ops()) {
                if ("nested".equals(op.op()) && op.artifactId() != null)
                    nestedByParent.computeIfAbsent(a.id(), k -> new ArrayList<>()).add(op);
            }
        }
        for (Artifact a : m.artifacts()) {
            if (a.isRoot())
                continue;
            List<Op> refs = nestedByParent.getOrDefault(a.parent(), List.of()).stream()
                    .filter(op -> a.id().equals(op.artifactId())).toList();
            if (refs.size() != 1)
                throw inv("non-root artifact must be referenced by exactly one nested op")
                        .param("id", a.id()).param("refs", refs.size());
        }

        for (Artifact a : m.artifacts())
            validateOps(a, byId);

        // invariant 2 (top-level tails): path normalization, collisions, reserved, sidecars
        Set<String> exactPaths = new HashSet<>();
        Set<String> foldedPaths = new HashSet<>();
        for (Artifact a : topLevel) {
            String p = a.path();
            checkTopPathShape(p);
            if (!exactPaths.add(p))
                throw new ArtifactPatchException(ArtifactPatchErrors.PATH_COLLISION,
                        "duplicate top-level artifact path").param("path", p);
            if (!foldedPaths.add(p.toLowerCase(Locale.ROOT)))
                throw new ArtifactPatchException(ArtifactPatchErrors.PATH_COLLISION,
                        "case-folding top-level artifact path collision").param("path", p);
            // sidecar ownership: an artifact path must not equal another's path + sidecar suffix
            for (String suf : SIDECAR_SUFFIXES)
                if (p.endsWith(suf) && exactPaths.contains(
                        p.substring(0, p.length() - suf.length())))
                    throw new ArtifactPatchException(ArtifactPatchErrors.PATH_OWNERSHIP_CONFLICT,
                            "artifact path collides with managed sidecar of another artifact")
                            .param("path", p);
        }
        for (Artifact a : topLevel) {
            for (String suf : SIDECAR_SUFFIXES) {
                String derived = a.path() + suf;
                if (exactPaths.contains(derived))
                    throw new ArtifactPatchException(ArtifactPatchErrors.PATH_OWNERSHIP_CONFLICT,
                            "artifact declares sidecar path owned by another artifact")
                            .param("path", derived);
            }
        }

        // invariant 4 (manifest side): blob key ↔ carrier-op cross reference
        Set<String> required = new HashSet<>();
        for (Artifact a : m.artifacts())
            for (Op op : a.ops())
                if (op.carriesBlob()) {
                    if (op.target() == null)
                        throw inv("carrier op without target").param("artifact", a.id());
                    required.add(op.target().raw());
                }
        for (String key : m.blobs().keySet())
            if (!required.contains(key))
                throw new ArtifactPatchException(ArtifactPatchErrors.BLOB_ORPHAN,
                        "blob not referenced by any carrier op").param("blob", key);
        for (String key : required)
            if (!m.blobs().containsKey(key))
                throw new ArtifactPatchException(ArtifactPatchErrors.BLOB_MISSING,
                        "carrier op payload blob missing from blobs").param("blob", key);

        // invariant 5 (tail): baseSet/targetSet recomputable from the top-level list
        verifySetDigest(m.baseSet(), topLevel, false);
        verifySetDigest(m.targetSet(), topLevel, true);
    }

    private static void validateOps(Artifact a, Map<String, Artifact> byId) {
        Set<String> opPaths = new HashSet<>();
        boolean hasReplaceAll = false;
        // design §3.7: replace-all is forbidden on dir artifacts (a directory
        // is never replaced by one blob; explicit rejection, no silent skip)
        if ("dir".equals(a.kind()) && !a.ops().isEmpty()
                && "replace-all".equals(a.ops().get(0).op()))
            throw inv("replace-all is not allowed on a dir artifact").param("id", a.id());
        for (Op op : a.ops()) {
            if (!Op.KINDS.contains(op.op()))
                throw inv("unknown op kind").param("op", op.op()).param("artifact", a.id());
            if ("replace-all".equals(op.op())) {
                hasReplaceAll = true;
                if (op.path() != null)
                    throw inv("replace-all must not carry path").param("artifact", a.id());
                continue;
            }
            if (op.path() == null || op.path().isEmpty())
                throw inv("op path required").param("op", op.op()).param("artifact", a.id());
            if (!opPaths.add(op.path()))
                throw inv("duplicate op path within artifact")
                        .param("path", op.path()).param("artifact", a.id());
            boolean isAdd = "add".equals(op.op());
            if (isAdd) {
                if (op.base() != null)
                    throw inv("add must not declare base").param("artifact", a.id());
                if (!op.target().raw().equals(op.target().logical()))
                    throw inv("add target must be a FILE entry (raw == logical)")
                            .param("artifact", a.id());
            } else if ("remove".equals(op.op())) {
                if (op.base() == null || op.target() != null)
                    throw inv("remove needs base and no target").param("artifact", a.id());
            } else if ("replace".equals(op.op())) {
                if (op.base() == null || op.target() == null)
                    throw inv("replace needs base and target").param("artifact", a.id());
            } else if ("nested".equals(op.op())) {
                if (op.artifactId() == null)
                    throw inv("nested op must reference its child artifact id")
                            .param("artifact", a.id());
                Artifact child = byId.get(op.artifactId());
                if (child == null)
                    throw inv("nested op references unknown artifact")
                            .param("artifact", a.id()).param("child", op.artifactId());
                if (!child.parent().equals(a.id()) || !child.entryPath().equals(op.path()))
                    throw inv("nested op / child artifact mapping mismatch")
                            .param("artifact", a.id()).param("child", op.artifactId());
                if (!refEq(op.base(), child.base()) || !refEq(op.target(), child.target()))
                    throw inv("nested op / child digests mismatch")
                            .param("artifact", a.id()).param("child", op.artifactId());
                if (!a.path().isEmpty() && op.path().startsWith(a.path() + "/"))
                    throw inv("nested entry path must be container-relative")
                            .param("artifact", a.id());
            }
            // remove/replace must not hit an entry owned by a listed child artifact (invariant 3 slice)
            if ("remove".equals(op.op()) || "replace".equals(op.op())) {
                for (Op other : a.ops())
                    if ("nested".equals(other.op()) && other.path().equals(op.path()))
                        throw inv("remove/replace conflicts with nested child artifact")
                                .param("artifact", a.id()).param("path", op.path());
            }
        }
        if (hasReplaceAll && a.ops().size() != 1)
            throw inv("replace-all must be the only op").param("artifact", a.id());

        // invariant 6: target never null; base null only for new artifacts
        if (a.target() == null)
            throw inv("artifact target is required").param("id", a.id());
        if (a.base() == null && a.ops().isEmpty())
            throw inv("new artifact (base null) must carry ops").param("id", a.id());

        // invariant 7: empty ops ⇔ unchanged (base == target, layouts equal, base present)
        boolean emptyOps = a.ops().isEmpty();
        boolean unchanged = a.base() != null
                && a.base().raw().equals(a.target().raw())
                && a.base().logical().equals(a.target().logical())
                && eq(a.baseLayout(), a.targetLayout());
        if (emptyOps && !unchanged)
            throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                    "empty ops declared for changed artifact").param("id", a.id());
        if (!emptyOps && unchanged)
            throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                    "ops declared for unchanged artifact").param("id", a.id());
    }

    private static void checkTopPathShape(String p) {
        if (p.isEmpty())
            throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                    "top-level artifact path empty");
        if (p.startsWith("/") || p.indexOf('\\') >= 0 || p.indexOf('\0') >= 0
                || p.endsWith("/"))
            throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                    "top-level artifact path not normalized").param("path", p);
        String first = p.split("/", 2)[0];
        if (PatchManifest.RESERVED_CONTROL_DIRS.contains(first))
            throw new ArtifactPatchException(ArtifactPatchErrors.PATH_RESERVED,
                    "top-level path enters the reserved control plane").param("path", p);
    }

    private static void verifySetDigest(PatchManifest.SetDigest declared,
            List<Artifact> topLevel, boolean targetSide) {
        List<LogicalDigester.SetMember> members = new ArrayList<>();
        for (Artifact a : topLevel.stream().sorted(ContainerOrder).toList()) {
            if (targetSide) {
                members.add(new LogicalDigester.SetMember(a.id(), a.path(), a.kind(),
                        a.targetLayout(), a.target().logical()));
            } else {
                if (a.base() == null)
                    continue; // base side excludes new artifacts
                members.add(new LogicalDigester.SetMember(a.id(), a.path(), a.kind(),
                        a.baseLayout(), a.base().logical()));
            }
        }
        String recomputed = LogicalDigester.setDigest(members);
        if (!recomputed.equals(declared.digest()))
            throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                    targetSide ? "targetSet digest mismatch" : "baseSet digest mismatch")
                    .param("expected", recomputed).param("declared", declared.digest());
        if (members.size() != declared.count())
            throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                    "set count mismatch")
                    .param("expected", members.size()).param("declared", declared.count());
    }

    private static final java.util.Comparator<Artifact> ContainerOrder = (x, y) ->
            ContainerView.compareUtf8(x.id(), y.id());

    // ===== field helpers =====

    private static Artifact artifact(Map<String, Object> m, Set<String> ids, int version) {
        for (String key : m.keySet())
            if (!ARTIFACT_FIELDS.contains(key))
                throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_UNKNOWN_FIELD,
                        "unknown artifact field").param("field", key);
        String kind = stringField(m, "kind");
        if (!"jar".equals(kind) && !"dir".equals(kind))
            throw inv("unsupported artifact kind").param("kind", kind);
        // plan 2669 Phase 2 (sequencing adjudication): kind dir must stay
        // readable under v1 as well; v2 dir manifests remain readable (§4.6).
        String baseLayout = optString(m, "baseLayout");
        String targetLayout = stringField(m, "targetLayout");
        if (!LAYOUTS.contains(targetLayout))
            throw inv("invalid targetLayout").param("layout", targetLayout);
        if (baseLayout != null && !LAYOUTS.contains(baseLayout))
            throw inv("invalid baseLayout").param("layout", baseLayout);
        EntryRef base = m.get("base") == null ? null : ref((Map<String, Object>) m.get("base"));
        EntryRef target = ref((Map<String, Object>) requireMap(m, "target"));
        if (!(m.get("ops") instanceof List<?> opsRaw))
            throw inv("ops must be an array");
        List<Op> ops = new ArrayList<>();
        for (Object o : opsRaw)
            ops.add(op((Map<String, Object>) o, version));
        return new Artifact(stringField(m, "id"), stringField(m, "path"), kind,
                baseLayout, targetLayout, optString(m, "parent"), optString(m, "entryPath"),
                base, target, List.copyOf(ops), m);
    }

    @SuppressWarnings("unchecked")
    private static Op op(Map<String, Object> m, int version) {
        // v1 carries the `stored` flag on nested ops; v2 (manifest-v2 schema)
        // requires the `method` enum on add/replace/nested and forbids `stored`
        Set<String> allowed = version >= PatchManifest.MAX_READ_VERSION
                ? Set.of("op", "path", "base", "target", "artifact", "method")
                : Set.of("op", "path", "base", "target", "artifact", "stored");
        for (String key : m.keySet())
            if (!allowed.contains(key))
                throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_UNKNOWN_FIELD,
                        "unknown op field").param("field", key);
        String op = stringField(m, "op");
        if (!Op.KINDS.contains(op))
            throw inv("unknown op kind").param("op", op);
        if (version >= PatchManifest.MAX_READ_VERSION) {
            boolean methodRequired = "add".equals(op) || "replace".equals(op)
                    || "nested".equals(op);
            if (m.containsKey("method")) {
                String method = stringField(m, "method");
                if (!"STORED".equals(method) && !"DEFLATED".equals(method))
                    throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                            "invalid op method").param("method", method);
            } else if (methodRequired) {
                throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                        "v2 op requires method").param("op", op);
            }
        }
        EntryRef base = m.get("base") == null ? null : ref((Map<String, Object>) m.get("base"));
        EntryRef target = m.get("target") == null ? null : ref((Map<String, Object>) m.get("target"));
        boolean stored = false;
        if (m.containsKey("stored") && !(m.get("stored") instanceof Boolean b))
            throw inv("stored must be boolean");
        if (m.get("stored") instanceof Boolean b)
            stored = b;
        // v2 carries the write method instead of the v1 `stored` flag; map it
        // onto the internal flag so apply reproduces the recorded method.
        if (version >= PatchManifest.MAX_READ_VERSION
                && "STORED".equals(m.get("method")))
            stored = true;
        return new Op(op, optString(m, "path"), base, target, optString(m, "artifact"),
                stored, m);
    }

    @SuppressWarnings("unchecked")
    private static EntryRef ref(Map<String, Object> m) {
        for (String key : m.keySet())
            if (!REF_FIELDS.contains(key))
                throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_UNKNOWN_FIELD,
                        "unknown EntryRef field").param("field", key);
        EntryRef r = EntryRef.of(m);
        requireHex(r.raw(), "raw");
        requireHex(r.logical(), "logical");
        return r;
    }

    private static PatchManifest.SetDigest setDigest(Map<String, Object> m) {
        if (m == null)
            throw inv("set digest required");
        for (String key : m.keySet())
            if (!Set.of("count", "digest").contains(key))
                throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_UNKNOWN_FIELD,
                        "unknown set field").param("field", key);
        Object count = m.get("count");
        if (!(count instanceof Long l) || l < 0)
            throw inv("set count must be a non-negative integer");
        String digest = stringField(m, "digest");
        requireHex(digest, "set digest");
        return new PatchManifest.SetDigest((int) (long) l, digest);
    }

    private static void expect(Map<String, Object> m, String field, String value) {
        String actual = stringField(m, field);
        if (!value.equals(actual))
            throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID, "field mismatch")
                    .param("field", field).param("expected", value).param("actual", actual);
    }

    private static String stringField(Map<String, Object> m, String field) {
        Object v = m.get(field);
        if (!(v instanceof String s))
            throw inv("field must be a string").param("field", field);
        return s;
    }

    private static String optString(Map<String, Object> m, String field) {
        Object v = m.get(field);
        return v instanceof String s ? s : null;
    }

    private static long intField(Map<String, Object> m, String field) {
        Object v = m.get(field);
        if (!(v instanceof Long l))
            throw inv("field must be an integer").param("field", field);
        return l;
    }

    private static Map<String, Object> requireMap(Map<String, Object> m, String field) {
        Object v = m.get(field);
        if (!(v instanceof Map<?, ?> mm))
            throw inv("field must be an object").param("field", field);
        return (Map<String, Object>) mm;
    }

    private static void requireHex(String value, String what) {
        if (value == null || !HEX64.matcher(value).matches())
            throw new ArtifactPatchException(ArtifactPatchErrors.HEX_INVALID,
                    "field must be 64 lowercase hex chars").param("what", what)
                    .param("value", value);
    }

    private static boolean refEq(EntryRef a, EntryRef b) {
        if (a == null || b == null)
            return a == b;
        return a.raw().equals(b.raw()) && a.logical().equals(b.logical());
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static ArtifactPatchException inv(String msg) {
        return new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT, msg);
    }
}
