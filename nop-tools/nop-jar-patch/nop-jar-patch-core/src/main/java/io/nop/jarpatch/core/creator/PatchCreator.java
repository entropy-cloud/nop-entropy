package io.nop.jarpatch.core.creator;

import io.nop.jarpatch.core.JarPatchErrors;
import io.nop.jarpatch.core.JarPatchException;
import io.nop.jarpatch.core.container.PatchContainerWriter;
import io.nop.jarpatch.core.digest.LogicalDigester;
import io.nop.jarpatch.core.manifest.EntryRef;
import io.nop.jarpatch.core.manifest.ManifestParser;
import io.nop.jarpatch.core.manifest.Op;
import io.nop.jarpatch.core.manifest.PatchManifest;
import io.nop.jarpatch.core.scanner.ContainerView;
import io.nop.jarpatch.core.scanner.EntryRecord;
import io.nop.jarpatch.core.scanner.JarScanner;
import io.nop.jarpatch.core.splice.JarSplicer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Single-artifact patch creation over plain jars (design §6): entry-level
 * diff, strategy selection (§6.5), target.raw replay on the actual base
 * bytes, manifest assembly and self-validation, bundle write-out.
 *
 * Wave 2 scope: one root artifact ({@code root}); nested entries are diffed
 * as plain entries (whole-blob replace, base method preserved); layout is
 * {@code plain} and no effective-target normalization runs.
 */
public final class PatchCreator {
    /** Per-op manifest overhead estimate for §6.5 costing. */
    static final int OP_OVERHEAD = 220;
    /** §6.5: patch may exceed target uncompressed size by at most 5% by default. */
    static final double MAX_GROWTH_RATIO = 1.05;

    /** Result of a create run (design §6.7, JSON-shaped fields). */
    public record CreateReport(Path patch, long patchSize, long targetSize, double savedRatio,
            String strategy, int addCount, int removeCount, int replaceCount,
            boolean serializationOnly, boolean rawNotInput, String baseSetDigest,
            String targetSetDigest) {
    }

    /** create options. */
    public record Options(boolean allowLarger, boolean preferReplaceAll, boolean dryRun) {
        public Options(boolean allowLarger, boolean preferReplaceAll) {
            this(allowLarger, preferReplaceAll, false);
        }

        public static Options defaults() {
            return new Options(false, false, false);
        }

        public static Options withReplaceAll() {
            return new Options(false, true, false);
        }

        /** §11.1: full checks, no -o write; size measured on a destination-external temp. */
        public static Options dryRunOptions() {
            return new Options(false, false, true);
        }
    }

    /**
     * Creates {@code patchPath} from base/target jars. Existing output without
     * an explicit force flag is rejected by the writer.
     */
    public CreateReport create(Path base, Path target, Path patchPath, Options options)
            throws IOException {
        ContainerView b = new JarScanner().scan(base);
        ContainerView t = new JarScanner().scan(target);

        // §6.3 entry-level diff
        List<Op> ops = new ArrayList<>();
        Map<String, byte[]> blobs = new LinkedHashMap<>();
        boolean serializationOnly = false;
        long diffCost = 0;
        int adds = 0, removes = 0, replaces = 0;

        for (EntryRecord te : t.entries()) {
            EntryRecord be = b.entry(te.path());
            if (be == null) {
                byte[] data = readEntry(target, te);
                blobs.put(te.rawSha256(), data);
                ops.add(new Op("add", te.path(), null,
                        new EntryRef(te.rawSha256(), te.logical()), null, false, Map.of()));
                adds++;
                diffCost += deflateCost(data);
            } else if (!be.logical().equals(te.logical())) {
                byte[] data = readEntry(target, te);
                blobs.put(te.rawSha256(), data);
                ops.add(new Op("replace", te.path(), new EntryRef(be.rawSha256(), be.logical()),
                        new EntryRef(te.rawSha256(), te.logical()), null, false, Map.of()));
                replaces++;
                diffCost += deflateCost(data);
            } else if (!be.rawSha256().equals(te.rawSha256())) {
                // logical identical, bytes differ: keep target bytes, report
                byte[] data = readEntry(target, te);
                blobs.put(te.rawSha256(), data);
                ops.add(new Op("replace", te.path(), new EntryRef(be.rawSha256(), be.logical()),
                        new EntryRef(te.rawSha256(), te.logical()), null, false, Map.of()));
                replaces++;
                serializationOnly = true;
                diffCost += deflateCost(data);
            }
        }
        for (EntryRecord be : b.entries())
            if (t.entry(be.path()) == null) {
                ops.add(new Op("remove", be.path(), new EntryRef(be.rawSha256(), be.logical()),
                        null, null, false, Map.of()));
                removes++;
            }

        // §6.5 strategy: whole-jar replace when the entry diff cannot win; also when
        // the entry diff is empty but the container bytes differ (invariant 7 forbids
        // empty ops with base.raw != target.raw): the metadata-level "serialization-only"
        // artifact difference can only be carried by replace-all (§6.3 note).
        byte[] targetBytes = Files.readAllBytes(target);
        String targetRaw = shaHex(targetBytes);
        long fullCost = deflateCost(targetBytes);
        boolean metadataOnly = ops.isEmpty() && !b.fileRawSha256().equals(targetRaw);
        boolean replaceAll = options.preferReplaceAll()
                || metadataOnly
                || (diffCost + (long) OP_OVERHEAD * ops.size() >= fullCost);
        if (replaceAll) {
            ops = List.of(new Op("replace-all", null, null,
                    new EntryRef(targetRaw, LogicalDigester.containerLogical(t)),
                    null, false, Map.of()));
            blobs = new LinkedHashMap<>();
            blobs.put(targetRaw, targetBytes);
            adds = removes = replaces = 0;
        }

        // target.raw replay on the actual base bytes (§6.6-3)
        Path replay = JarSplicer.splice(base, ops, blobs::get);
        String replayRaw;
        String replayLogical;
        try {
            replayRaw = shaHex(Files.readAllBytes(replay));
            replayLogical = LogicalDigester.containerLogical(new JarScanner().scan(replay));
        } finally {
            Files.deleteIfExists(replay);
        }
        String targetLogical = LogicalDigester.containerLogical(t);
        if (!replayLogical.equals(targetLogical))
            throw new JarPatchException(JarPatchErrors.DIGEST_MISMATCH,
                    "replayed logical differs from effective target (generator bug)")
                    .param("replay", replayLogical).param("target", targetLogical);
        boolean rawNotInput = !replayRaw.equals(targetRaw); // report-grade (§3.5)

        // assemble + self-validate (§6.6-4); the §6.6-5 dry-run apply self-check
        // runs after assembly (plan 2665 M1 adjudication, backfilled in place)
        Map<String, Object> manifest = assemble(b, t, ops, blobs, replayRaw,
                base.getFileName().toString());
        byte[] manifestBytes = io.nop.jarpatch.core.json.CanonicalJson.write(manifest);
        ManifestParser.parse(manifestBytes);

        // §6.6-5 full dry-run apply self-check (plan 2665 M1 adjudication, backfilled):
        // the freshly built container must survive a complete logical-mode apply
        // simulation against the actual base before it is written out (raw equality
        // is enforced by the replay step above)
        PatchContainerWriter writer = new PatchContainerWriter();
        byte[] containerBytes = writer.write(manifestBytes, null, blobs);
        Path selfPatch = Files.createTempFile("njp-self-check-", ".njp");
        Path selfOut = Files.createTempFile("njp-self-check-out-", ".jar");
        try {
            Files.deleteIfExists(selfOut); // apply requires a non-existing output
            Files.write(selfPatch, containerBytes);
            // logical mode: serialization-only patches (target.logical == base.logical)
            // would trip §7.2's target-branch CONFLICT_EXACT in exact mode; replay raw
            // is already guaranteed equal to target.raw by the replay step above
            new io.nop.jarpatch.core.applier.PatchApplier().applySingle(
                    selfPatch, base, selfOut,
                    io.nop.jarpatch.core.applier.PatchApplier.Options.logical());
        } finally {
            Files.deleteIfExists(selfPatch);
            Files.deleteIfExists(selfOut);
        }

        if (options.dryRun()) {
            // §11.1: no -o write; validate -o existence rule and report size from
            // a destination-external temp measurement
            if (Files.exists(patchPath))
                throw new JarPatchException(JarPatchErrors.OUTPUT_EXISTS,
                        "output already exists").param("path", patchPath.toString());
            Path measure = Files.createTempFile("njp-dryrun-", ".njp");
            try {
                Files.write(measure, containerBytes);
                long patchSize = Files.size(measure);
                return reportFor(patchPath, patchSize, targetBytes, strategyOf(replaceAll,
                        metadataOnly, serializationOnly), adds, removes, replaces,
                        serializationOnly || metadataOnly, rawNotInput, manifest);
            } finally {
                Files.deleteIfExists(measure);
            }
        }

        writer.writeTo(manifestBytes, null, blobs, patchPath, false);
        long patchSize = Files.size(patchPath);
        long targetUncompressed = t.uncompressedTotal();
        if (patchSize > targetUncompressed * MAX_GROWTH_RATIO && !options.allowLarger()
                && !replaceAll && !ops.isEmpty())
            throw new JarPatchException(JarPatchErrors.LIMIT_PATCH_GROWTH,
                    "patch is not significantly smaller than the target; distribute the full "
                            + "artifact instead").param("patchSize", patchSize)
                    .param("targetUncompressed", targetUncompressed)
                    .param("limitRatio", MAX_GROWTH_RATIO);

        return reportFor(patchPath, patchSize, targetBytes,
                strategyOf(replaceAll, metadataOnly, serializationOnly), adds, removes,
                replaces, serializationOnly || metadataOnly, rawNotInput, manifest);
    }

    private static String strategyOf(boolean replaceAll, boolean metadataOnly,
            boolean serializationOnly) {
        return replaceAll ? (metadataOnly ? "serialization-only" : "replace-all")
                : serializationOnly ? "serialization-only" : "diff";
    }

    private static CreateReport reportFor(Path patch, long patchSize, byte[] targetBytes,
            String strategy, int adds, int removes, int replaces, boolean serializationOnly,
            boolean rawNotInput, Map<String, Object> manifest) {
        double savedRatio = targetBytes.length == 0 ? 0
                : 1.0 - (double) patchSize / targetBytes.length;
        return new CreateReport(patch, patchSize, targetBytes.length, savedRatio,
                strategy, adds, removes, replaces, serializationOnly, rawNotInput,
                manifestBaseSetDigest(manifest), manifestTargetSetDigest(manifest));
    }

    // ===== manifest assembly =====

    private Map<String, Object> assemble(ContainerView b, ContainerView t, List<Op> ops,
            Map<String, byte[]> blobs, String replayRaw, String rootPath) {
        Map<String, Object> root = new TreeMap<>();
        root.put("format", PatchManifest.FORMAT);
        root.put("formatVersion", (long) PatchManifest.CURRENT_VERSION);
        root.put("digestAlgorithm", PatchManifest.DIGEST_ALGORITHM);
        root.put("logicalModel", PatchManifest.LOGICAL_MODEL);
        root.put("writerProfile", JarSplicer.PROFILE_SPLICE);

        Map<String, Object> artifact = new TreeMap<>();
        artifact.put("id", "root");
        artifact.put("path", rootPath);
        artifact.put("kind", "jar");
        artifact.put("baseLayout", "plain");
        artifact.put("targetLayout", "plain");
        artifact.put("parent", null);
        artifact.put("entryPath", null);
        artifact.put("base", new TreeMap<>(Map.of(
                "raw", b.fileRawSha256(),
                "logical", LogicalDigester.containerLogical(b))));
        artifact.put("target", new TreeMap<>(Map.of(
                "raw", replayRaw,
                "logical", LogicalDigester.containerLogical(t))));
        List<Object> opMaps = new ArrayList<>();
        for (Op op : ops) {
            Map<String, Object> om = new TreeMap<>();
            om.put("op", op.op());
            if (op.path() != null)
                om.put("path", op.path());
            if (op.base() != null)
                om.put("base", new TreeMap<>(Map.of("raw", op.base().raw(),
                        "logical", op.base().logical())));
            if (op.target() != null)
                om.put("target", new TreeMap<>(Map.of("raw", op.target().raw(),
                        "logical", op.target().logical())));
            opMaps.add(om);
        }
        artifact.put("ops", opMaps);
        List<Object> artifacts = new ArrayList<>();
        artifacts.add(artifact);
        root.put("artifacts", artifacts);

        Map<String, Object> blobsOut = new TreeMap<>();
        for (var e : blobs.entrySet())
            blobsOut.put(e.getKey(), (long) e.getValue().length);
        root.put("blobs", blobsOut);

        String baseSet = LogicalDigester.setDigest(List.of(new LogicalDigester.SetMember(
                "root", rootPath, "jar", "plain", LogicalDigester.containerLogical(b))));
        String targetSet = LogicalDigester.setDigest(List.of(new LogicalDigester.SetMember(
                "root", rootPath, "jar", "plain", LogicalDigester.containerLogical(t))));
        root.put("baseSet", new TreeMap<>(Map.of("count", 1L, "digest", baseSet)));
        root.put("targetSet", new TreeMap<>(Map.of("count", 1L, "digest", targetSet)));
        return root;
    }

    static String manifestBaseSetDigest(Map<String, Object> m) {
        return setOf(m, "baseSet");
    }

    static String manifestTargetSetDigest(Map<String, Object> m) {
        return setOf(m, "targetSet");
    }

    private static String setOf(Map<String, Object> m, String key) {
        return (String) ((Map<?, ?>) m.get(key)).get("digest");
    }

    static long deflateCost(byte[] data) {
        // estimate the bundle cost by actually deflating at level 6
        java.util.zip.Deflater def = new java.util.zip.Deflater(6, true);
        def.setInput(data);
        def.finish();
        byte[] buf = new byte[1 << 16];
        long total = 0;
        while (!def.finished()) {
            total += def.deflate(buf);
        }
        def.end();
        return total;
    }

    private static byte[] readEntry(Path jar, EntryRecord e) throws IOException {
        try (ZipFile zf = new ZipFile(jar.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry ze = zf.getEntry(e.path());
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            try (InputStream in = zf.getInputStream(ze)) {
                byte[] buf = new byte[1 << 16];
                int r;
                while ((r = in.read(buf)) != -1)
                    out.write(buf, 0, r);
            }
            return out.toByteArray();
        }
    }

    static String shaHex(byte[] data) {
        return LogicalDigester.bytesToHex(LogicalDigester.sha256().digest(data));
    }
}
