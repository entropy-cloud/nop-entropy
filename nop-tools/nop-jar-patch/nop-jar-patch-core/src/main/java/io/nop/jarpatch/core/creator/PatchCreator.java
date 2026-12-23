package io.nop.jarpatch.core.creator;

import io.nop.jarpatch.core.JarPatchErrors;
import io.nop.jarpatch.core.JarPatchException;
import io.nop.jarpatch.core.container.PatchContainerWriter;
import io.nop.jarpatch.core.creator.PatchCreator.CreateReport;
import io.nop.jarpatch.core.digest.LogicalDigester;
import io.nop.jarpatch.core.layout.SpringBootLayouts;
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
 * Patch creation (design §6). Wave 2 covered the single plain artifact;
 * Wave 3 adds the nested artifact tree (§6.4): each changed nested jar
 * becomes a child artifact ({@code parent!/entryPath}) with its own diff,
 * whole-entry replace chosen by cost, and a child-level {@code target.raw}
 * replay (§6.6-3). Spring Boot layouts are detected and validated; index
 * normalization lands as planNormalize ops (plan 2666 Phase 3).
 */
public final class PatchCreator {
    static final int OP_OVERHEAD = 220;
    static final double MAX_GROWTH_RATIO = 1.05;

    /** Result of a create run (design §6.7, JSON-shaped fields). */
    public record CreateReport(Path patch, long patchSize, long targetSize, double savedRatio,
            String strategy, int addCount, int removeCount, int replaceCount, int nestedCount,
            boolean serializationOnly, boolean rawNotInput, String baseSetDigest,
            String targetSetDigest) {
    }

    /** create options. */
    public record Options(boolean allowLarger, boolean preferReplaceAll, boolean dryRun,
            boolean noRecursive, boolean strictLayout) {
        public Options(boolean allowLarger, boolean preferReplaceAll) {
            this(allowLarger, preferReplaceAll, false, false, false);
        }

        public static Options defaults() {
            return new Options(false, false, false, false, false);
        }

        public static Options withReplaceAll() {
            return new Options(false, true, false, false, false);
        }

        public static Options dryRunOptions() {
            return new Options(false, false, true, false, false);
        }
    }

    /** Internal accumulation for one artifact build. */
    private static final class Built {
        final String id;
        final List<Op> ops = new ArrayList<>();
        final Map<String, byte[]> blobs = new LinkedHashMap<>();
        final List<Map<String, Object>> children = new ArrayList<>();
        String replayRaw;
        String baseLayout = SpringBootLayouts.PLAIN;
        String targetLayout = SpringBootLayouts.PLAIN;
        boolean serializationOnly;
        boolean metadataOnly;
        int adds, removes, replaces, nestedCount;
        ContainerView baseView;
        ContainerView targetView;

        byte[] replayBytes;
        final Map<String, byte[]> nestedChildren = new LinkedHashMap<>();
        String deployPath;
        String entryPath;

        Built(String id) {
            this.id = id;
        }
    }

    public CreateReport create(Path base, Path target, Path patchPath, Options options)
            throws IOException {
        List<Map<String, Object>> children = new ArrayList<>();
        Map<String, byte[]> allBlobs = new LinkedHashMap<>();
        Built built = buildArtifact(base, target, "root", null, 0, options, children, allBlobs);
        String targetRaw = shaHex(Files.readAllBytes(target));

        // assemble manifest (root + children), self-validate, self-check, write
        Map<String, Object> manifest = assembleManifest(built, children, allBlobs,
                targetRaw, base.getFileName().toString());
        byte[] manifestBytes = io.nop.jarpatch.core.json.CanonicalJson.write(manifest);
        ManifestParser.parse(manifestBytes);

        // §6.6-5 full dry-run apply self-check (plan 2664/2665 adjudication): the
        // freshly built container must survive an apply simulation on the actual base
        PatchContainerWriter writer = new PatchContainerWriter();
        byte[] containerBytes = writer.write(manifestBytes, null, allBlobs);
        Path selfPatch = Files.createTempFile("njp-self-check-", ".njp");
        Path selfOut = Files.createTempFile("njp-self-check-out-", ".jar");
        try {
            Files.deleteIfExists(selfOut);
            Files.write(selfPatch, containerBytes);
            new io.nop.jarpatch.core.applier.PatchApplier().applySingle(selfPatch, base, selfOut,
                    io.nop.jarpatch.core.applier.PatchApplier.Options.logical());
        } finally {
            Files.deleteIfExists(selfPatch);
            Files.deleteIfExists(selfOut);
        }

        if (options.dryRun()) {
            if (Files.exists(patchPath))
                throw new JarPatchException(JarPatchErrors.OUTPUT_EXISTS,
                        "output already exists").param("path", patchPath.toString());
            Path measure = Files.createTempFile("njp-dryrun-", ".njp");
            try {
                Files.write(measure, containerBytes);
                return reportFor(patchPath, Files.size(measure), targetRaw,
                        strategyOf(built), built, manifest);
            } finally {
                Files.deleteIfExists(measure);
            }
        }

        writer.writeTo(manifestBytes, null, allBlobs, patchPath, false);
        long patchSize = Files.size(patchPath);
        long targetUncompressed = built.targetView.uncompressedTotal();
        if (patchSize > targetUncompressed * MAX_GROWTH_RATIO && !options.allowLarger()
                && !"replace-all".equals(built.ops.isEmpty() ? "" : built.ops.get(0).op())
                && !built.ops.isEmpty())
            throw new JarPatchException(JarPatchErrors.LIMIT_PATCH_GROWTH,
                    "patch is not significantly smaller than the target; distribute the full "
                            + "artifact instead").param("patchSize", patchSize)
                    .param("targetUncompressed", targetUncompressed)
                    .param("limitRatio", MAX_GROWTH_RATIO);
        return reportFor(patchPath, patchSize, targetRaw, strategyOf(built), built, manifest);
    }

    private static String strategyOf(Built b) {
        if (!b.ops.isEmpty() && "replace-all".equals(b.ops.get(0).op()))
            return b.metadataOnly ? "serialization-only" : "replace-all";
        return b.serializationOnly ? "serialization-only" : "diff";
    }

    private static CreateReport reportFor(Path patch, long patchSize, String targetRaw,
            String strategy, Built b, Map<String, Object> manifest) {
        double savedRatio = targetRaw.isEmpty() ? 0
                : 1.0 - (double) patchSize / b.targetView.uncompressedTotal();
        return new CreateReport(patch, patchSize, b.targetView.uncompressedTotal(),
                savedRatio, strategy, b.adds, b.removes, b.replaces, b.nestedCount,
                b.serializationOnly || b.metadataOnly, false,
                manifestBaseSetDigest(manifest), manifestTargetSetDigest(manifest));
    }

    /**
     * Builds one artifact (root or nested child) and recurses into changed
     * nested jars. Child artifacts are appended to {@code children}; their
     * carrier blobs are merged into {@code allBlobs} (global blob table).
     */
    private Built buildArtifact(Path base, Path target, String id, String entryPath,
            int depth, Options options, List<Map<String, Object>> children,
            Map<String, byte[]> allBlobs) throws IOException {
        Built b = new Built(id);
        b.deployPath = base.getFileName().toString();
        b.entryPath = entryPath;
        b.baseView = new JarScanner().scan(base);
        b.targetView = new JarScanner().scan(target);

        // layout detection/validation (Wave 3): root layouts must match and be valid
        var baseAttrs = SpringBootLayouts.manifestAttrs(b.baseView);
        var targetAttrs = SpringBootLayouts.manifestAttrs(b.targetView);
        b.baseLayout = SpringBootLayouts.detect(b.baseView, baseAttrs);
        b.targetLayout = SpringBootLayouts.detect(b.targetView, targetAttrs);
        boolean bootLayout = SpringBootLayouts.BOOT_JAR.equals(b.targetLayout)
                || SpringBootLayouts.BOOT_WAR.equals(b.targetLayout);
        SpringBootLayouts.validate(b.baseLayout, b.baseView, baseAttrs, options.strictLayout());
        SpringBootLayouts.validate(b.targetLayout, b.targetView, targetAttrs,
                options.strictLayout());
        if (!b.baseLayout.equals(b.targetLayout))
            throw new JarPatchException(JarPatchErrors.LAYOUT_INVALID,
                    "base and target layouts differ").param("base", b.baseLayout)
                    .param("target", b.targetLayout);

        boolean boot = bootLayout;
        long diffCost = 0;

        for (EntryRecord te : b.targetView.entries()) {
            EntryRecord be = b.baseView.entry(te.path());
            if (be == null) {
                byte[] data = b.targetView.entryBytes(te.path());
                allBlobs.put(te.rawSha256(), data);
                b.ops.add(new Op("add", te.path(), null,
                        new EntryRef(te.rawSha256(), te.logical()), null, false, Map.of()));
                b.adds++;
                diffCost += deflateCost(data);
            } else if (!be.logical().equals(te.logical())) {
                if (te.isNested() && !options.noRecursive() && depth < 3) {
                    nestedOrReplace(base, target, be, te, id, depth, options, b, children,
                            allBlobs, boot);
                } else {
                    byte[] data = b.targetView.entryBytes(te.path());
                    allBlobs.put(te.rawSha256(), data);
                    b.ops.add(new Op("replace", te.path(),
                            new EntryRef(be.rawSha256(), be.logical()),
                            new EntryRef(te.rawSha256(), te.logical()), null, false, Map.of()));
                    b.replaces++;
                    diffCost += deflateCost(data);
                }
            } else if (!be.rawSha256().equals(te.rawSha256())) {
                byte[] data = b.targetView.entryBytes(te.path());
                allBlobs.put(te.rawSha256(), data);
                b.ops.add(new Op("replace", te.path(), new EntryRef(be.rawSha256(), be.logical()),
                        new EntryRef(te.rawSha256(), te.logical()), null, false, Map.of()));
                b.replaces++;
                b.serializationOnly = true;
                diffCost += deflateCost(data);
            }
        }
        for (EntryRecord be : b.baseView.entries())
            if (b.targetView.entry(be.path()) == null) {
                b.ops.add(new Op("remove", be.path(), new EntryRef(be.rawSha256(), be.logical()),
                        null, null, false, Map.of()));
                b.removes++;
            }

        // §6.5 artifact-level strategy
        byte[] targetBytes = Files.readAllBytes(target);
        String targetRaw = shaHex(targetBytes);
        long fullCost = deflateCost(targetBytes);
        boolean metadataOnly = b.ops.isEmpty() && !b.baseView.fileRawSha256().equals(targetRaw);
        boolean replaceAll = options.preferReplaceAll() || metadataOnly
                || (diffCost + (long) OP_OVERHEAD * b.ops.size() >= fullCost);
        if (replaceAll) {
            b.ops.clear();
            b.ops.add(new Op("replace-all", null, null,
                    new EntryRef(targetRaw, LogicalDigester.containerLogical(b.targetView)),
                    null, false, Map.of()));
            b.blobs.clear();
            allBlobs.clear(); // replace-all is exclusive: no other blobs may remain
            b.blobs.put(targetRaw, targetBytes);
            allBlobs.put(targetRaw, targetBytes);
            b.adds = b.removes = b.replaces = b.nestedCount = 0;
            b.metadataOnly = metadataOnly;
        }

        // target.raw replay on the actual base bytes (§6.6-3)
        Path replay = JarSplicer.splice(base, b.ops, allBlobs::get, b.nestedChildren);
        try {
            b.replayBytes = Files.readAllBytes(replay);
            b.replayRaw = shaHex(b.replayBytes);
            String replayLogical = LogicalDigester.containerLogical(new JarScanner().scan(replay));
            String targetLogical = LogicalDigester.containerLogical(b.targetView);
            if (!replayLogical.equals(targetLogical))
                throw new JarPatchException(JarPatchErrors.DIGEST_MISMATCH,
                        "replayed logical differs from effective target (generator bug)")
                        .param("artifact", id).param("replay", replayLogical)
                        .param("target", targetLogical);
        } finally {
            Files.deleteIfExists(replay);
        }
        return b;
    }

    /** §6.4 nested cost choice: child patch vs whole-entry replace. */
    private void nestedOrReplace(Path baseFile, Path targetFile, EntryRecord be, EntryRecord te,
            String parentId, int depth, Options options, Built parent,
            List<Map<String, Object>> children, Map<String, byte[]> allBlobs, boolean boot)
            throws IOException {
        Path baseChild = extractEntry(baseFile, be.path());
        Path targetChild = extractEntry(targetFile, te.path());
        try {
            String childId = parentId + "!/" + te.path();
            Built child = buildArtifact(baseChild, targetChild, childId, te.path(), depth + 1,
                    options, children, allBlobs);
            long childCost = deflateCostSum(child.blobs) + (long) OP_OVERHEAD * child.ops.size()
                    + OP_OVERHEAD;
            long fullCost = deflateCost(parent.targetView.entryBytes(te.path()));
            if (childCost < fullCost) {
                // nested op: bytes are rebuilt by the child artifact (not a parent blob)
                parent.ops.add(new Op("nested", te.path(),
                        new EntryRef(be.rawSha256(), be.logical()),
                        new EntryRef(child.replayRaw, te.logical()), child.id, boot, Map.of()));
                parent.nestedCount++;
                parent.nestedChildren.put(te.path(), child.replayBytes);
                children.add(artifactMap(child, child.deployPath));
                // child blobs belong to the global table (invariant 4)
                allBlobs.putAll(child.blobs);
            } else {
                byte[] data = parent.targetView.entryBytes(te.path());
                allBlobs.put(te.rawSha256(), data);
                parent.ops.add(new Op("replace", te.path(),
                        new EntryRef(be.rawSha256(), be.logical()),
                        new EntryRef(te.rawSha256(), te.logical()), null, false, Map.of()));
                parent.replaces++;
            }
        } finally {
            Files.deleteIfExists(baseChild);
            Files.deleteIfExists(targetChild);
        }
    }

    /** Assembles the artifact object tree for the built root + children. */
    private Map<String, Object> assembleManifest(Built root, List<Map<String, Object>> children,
            Map<String, byte[]> allBlobs, String targetRaw, String rootPath) {
        Map<String, Object> rootM = new TreeMap<>();
        rootM.put("format", PatchManifest.FORMAT);
        rootM.put("formatVersion", (long) PatchManifest.CURRENT_VERSION);
        rootM.put("digestAlgorithm", PatchManifest.DIGEST_ALGORITHM);
        rootM.put("logicalModel", PatchManifest.LOGICAL_MODEL);
        rootM.put("writerProfile", JarSplicer.PROFILE_SPLICE);
        List<Object> artifacts = new ArrayList<>();
        artifacts.add(artifactMap(root, rootPath));
        artifacts.addAll(children);
        rootM.put("artifacts", artifacts);
        Map<String, Object> blobsOut = new TreeMap<>();
        for (var e : allBlobs.entrySet())
            blobsOut.put(e.getKey(), (long) e.getValue().length);
        rootM.put("blobs", blobsOut);
        String baseSet = LogicalDigester.setDigest(List.of(new LogicalDigester.SetMember(
                "root", rootPath, "jar", root.baseLayout,
                LogicalDigester.containerLogical(root.baseView))));
        String targetSet = LogicalDigester.setDigest(List.of(new LogicalDigester.SetMember(
                "root", rootPath, "jar", root.targetLayout,
                LogicalDigester.containerLogical(root.targetView))));
        rootM.put("baseSet", new TreeMap<>(Map.of("count", 1L, "digest", baseSet)));
        rootM.put("targetSet", new TreeMap<>(Map.of("count", 1L, "digest", targetSet)));
        return rootM;
    }

    private Map<String, Object> artifactMap(Built b, String path) {
        Map<String, Object> m = new TreeMap<>();
        m.put("id", b.id);
        m.put("path", path);
        m.put("kind", "jar");
        m.put("baseLayout", b.baseLayout);
        m.put("targetLayout", b.targetLayout);
        m.put("parent", b.id.equals("root") ? null : "root");
        m.put("entryPath", b.entryPath);
        m.put("base", new TreeMap<>(Map.of(
                "raw", b.baseView.fileRawSha256(),
                "logical", LogicalDigester.containerLogical(b.baseView))));
        m.put("target", new TreeMap<>(Map.of("raw", b.replayRaw, "logical",
                LogicalDigester.containerLogical(b.targetView))));
        List<Object> ops = new ArrayList<>();
        for (Op op : b.ops) {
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
            if (op.artifactId() != null)
                om.put("artifact", op.artifactId());
            if ("nested".equals(op.op()))
                om.put("stored", op.stored());
            ops.add(om);
        }
        m.put("ops", ops);
        return m;
    }

    /** Extracts one entry's uncompressed bytes to a temp file. */
    static Path extractEntry(Path jar, String entryPath) throws IOException {
        Path out = Files.createTempFile("njp-extract-", ".jar");
        try (ZipFile zf = new ZipFile(jar.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry ze = zf.getEntry(entryPath);
            if (ze == null)
                throw new JarPatchException(JarPatchErrors.MANIFEST_INVARIANT,
                        "entry missing in base jar").param("path", entryPath);
            try (InputStream in = zf.getInputStream(ze)) {
                Files.copy(in, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            Files.deleteIfExists(out);
            throw e;
        }
        return out;
    }

    private static long deflateCostSum(Map<String, byte[]> blobs) {
        long total = 0;
        for (byte[] b : blobs.values())
            total += deflateCost(b);
        return total;
    }

    static long deflateCost(byte[] data) {
        java.util.zip.Deflater def = new java.util.zip.Deflater(6, true);
        def.setInput(data);
        def.finish();
        byte[] buf = new byte[1 << 16];
        long total = 0;
        while (!def.finished())
            total += def.deflate(buf);
        def.end();
        return total;
    }

    static String shaHex(byte[] data) {
        return LogicalDigester.bytesToHex(LogicalDigester.sha256().digest(data));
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
}
