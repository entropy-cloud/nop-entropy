package io.nop.artifactpatch.core.creator;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.container.StagingBlobStore;
import io.nop.artifactpatch.core.container.PatchContainerWriter;
import io.nop.artifactpatch.core.creator.PatchCreator.CreateReport;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.layout.SpringBootLayouts;
import io.nop.artifactpatch.core.manifest.EntryRef;
import io.nop.artifactpatch.core.manifest.ManifestParser;
import io.nop.artifactpatch.core.manifest.Op;
import io.nop.artifactpatch.core.manifest.PatchManifest;
import io.nop.artifactpatch.core.scanner.ContainerView;
import io.nop.artifactpatch.core.scanner.EntryRecord;
import io.nop.artifactpatch.core.scanner.JarScanner;
import io.nop.artifactpatch.core.splice.JarSplicer;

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
import java.util.zip.ZipOutputStream;
import java.util.stream.Stream;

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
            boolean serializationOnly, boolean rawNotInput, int strippedCount,
            String baseSetDigest, String targetSetDigest, java.util.List<String> warnings) {
    }

    /** create options. */
    public record Options(boolean allowLarger, boolean preferReplaceAll, boolean dryRun,
            boolean noRecursive, boolean strictLayout, boolean fixDerived, boolean dropLayers,
            boolean stripSignatures, boolean forceStored,
            StrategyConfig strategyConfig, boolean upgradeMode) {
        public Options(boolean allowLarger, boolean preferReplaceAll) {
            this(allowLarger, preferReplaceAll, false, false, false, false, false, false,
                    false, null, false);
        }

        public Options(boolean allowLarger, boolean preferReplaceAll, boolean dryRun,
                boolean noRecursive, boolean strictLayout) {
            this(allowLarger, preferReplaceAll, dryRun, noRecursive, strictLayout, false,
                    false, false, false, null, false);
        }

        public Options(boolean allowLarger, boolean preferReplaceAll, boolean dryRun,
                boolean noRecursive, boolean strictLayout, boolean fixDerived,
                boolean dropLayers, boolean stripSignatures) {
            this(allowLarger, preferReplaceAll, dryRun, noRecursive, strictLayout, fixDerived,
                    dropLayers, stripSignatures, false, null, false);
        }

        public Options(boolean allowLarger, boolean preferReplaceAll, boolean dryRun,
                boolean noRecursive, boolean strictLayout, boolean fixDerived,
                boolean dropLayers, boolean stripSignatures, boolean forceStored) {
            this(allowLarger, preferReplaceAll, dryRun, noRecursive, strictLayout, fixDerived,
                    dropLayers, stripSignatures, forceStored, null, false);
        }

        public static Options defaults() {
            return new Options(false, false, false, false, false, false, false, false,
                    false, null, false);
        }

        public static Options withReplaceAll() {
            return new Options(false, true, false, false, false, false, false, false,
                    false, null, false);
        }

        public static Options dryRunOptions() {
            return new Options(false, false, true, false, false, false, false, false,
                    false, null, false);
        }
    }

    /** Internal accumulation for one artifact build. */
    private static final class Built {
        final String id;
        final List<Op> ops = new ArrayList<>();
        /** Digests of blobs produced by this artifact build (rollback scoping). */
        final java.util.LinkedHashSet<String> blobDigests = new java.util.LinkedHashSet<>();
        final List<Map<String, Object>> children = new ArrayList<>();
        String replayRaw;
        String baseLayout = SpringBootLayouts.PLAIN;
        String targetLayout = SpringBootLayouts.PLAIN;
        boolean serializationOnly;
        boolean metadataOnly;
        int strippedCount;
        int adds, removes, replaces, nestedCount;
        ContainerView baseView;
        ContainerView targetView;

        /** Replay file of this artifact (kept for the parent splice, deleted by create()). */
        Path replayPath;
        final Map<String, Path> nestedChildren = new LinkedHashMap<>();
        String deployPath;
        String entryPath;

        Built(String id) {
            this.id = id;
        }
    }

    public CreateReport create(Path base, Path target, Path patchPath, Options options)
            throws IOException {
        List<Map<String, Object>> children = new ArrayList<>();
        Path stageDir = Files.createTempDirectory("njp-create-blobs-");
        List<Path> replayFiles = new ArrayList<>();
        try (StagingBlobStore allBlobs = new StagingBlobStore(stageDir)) {
            Built built = buildArtifact(base, target, "root", null, 0, options, children,
                    allBlobs, replayFiles);
            String targetRaw = streamSha256(target);

            // assemble manifest (root + children), self-validate, self-check, write
            Map<String, Object> manifest = assembleManifest(built, children, allBlobs,
                    targetRaw, base.getFileName().toString());
            byte[] manifestBytes = io.nop.artifactpatch.core.json.CanonicalJson.write(manifest);
            ManifestParser.parse(manifestBytes);

            // §6.6-5 full dry-run apply self-check (plan 2664/2665 adjudication): the
            // freshly built container must survive an apply simulation on the actual base
            PatchContainerWriter writer = new PatchContainerWriter();
            Path selfPatch = Files.createTempFile("njp-self-check-", ".nap");
            Path selfOut = Files.createTempFile("njp-self-check-out-", ".jar");
            try {
                Files.deleteIfExists(selfOut);
                writer.writeTo(manifestBytes, null, allBlobs, selfPatch, true);
                // self-check is a dry-run apply: skips lock acquisition (avoids
                // JVM-wide OverlappingFileLockException) and skips journal writes
                new io.nop.artifactpatch.core.applier.PatchApplier().applySingle(selfPatch, base, selfOut,
                        io.nop.artifactpatch.core.applier.PatchApplier.Options.dryRun(io.nop.artifactpatch.core.applier.PatchApplier.Mode.LOGICAL));
            } finally {
                Files.deleteIfExists(selfPatch);
                Files.deleteIfExists(selfOut);
            }

            if (options.dryRun()) {
                if (Files.exists(patchPath))
                    throw new ArtifactPatchException(ArtifactPatchErrors.OUTPUT_EXISTS,
                            "output already exists").param("path", patchPath.toString());
                Path measure = Files.createTempFile("njp-dryrun-", ".nap");
                try {
                    writer.writeTo(manifestBytes, null, allBlobs, measure, true);
                    return reportFor(patchPath, Files.size(measure),
                            strategyOf(built), built, manifest,
                            upgradeWarnings(options, built, children));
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
                throw new ArtifactPatchException(ArtifactPatchErrors.LIMIT_PATCH_GROWTH,
                        "patch is not significantly smaller than the target; distribute the full "
                                + "artifact instead").param("patchSize", patchSize)
                        .param("targetUncompressed", targetUncompressed)
                        .param("limitRatio", MAX_GROWTH_RATIO);
            return reportFor(patchPath, patchSize, strategyOf(built), built, manifest,
                    upgradeWarnings(options, built, children));
        } finally {
            for (Path p : replayFiles)
                Files.deleteIfExists(p);
            deleteTree(stageDir);
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir))
            return; // already removed (e.g. by StagingBlobStore.close())
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best-effort staging cleanup
                }
            });
        }
    }

    /**
     * Upgrade-package semantics (WI55): deletions are allowed but must not be
     * silent — every diff-derived remove is surfaced as an explicit warning in
     * the create report (and on stderr by the CLI).
     */
    private static java.util.List<String> upgradeWarnings(Options options, Built root,
            List<Map<String, Object>> children) {
        if (!options.upgradeMode())
            return java.util.List.of();
        List<String> out = new ArrayList<>();
        for (Op op : root.ops)
            if ("remove".equals(op.op()))
                out.add("upgrade mode: entry deleted: " + op.path() + " (artifact "
                        + root.id + ")");
        for (Map<String, Object> child : children)
            for (Object o : (List<?>) child.get("ops")) {
                @SuppressWarnings("unchecked")
                Map<String, Object> om = (Map<String, Object>) o;
                if ("remove".equals(om.get("op")))
                    out.add("upgrade mode: entry deleted: " + om.get("path")
                            + " (artifact " + child.get("id") + ")");
            }
        return out;
    }

    private static String strategyOf(Built b) {
        if (!b.ops.isEmpty() && "replace-all".equals(b.ops.get(0).op()))
            return b.metadataOnly ? "serialization-only" : "replace-all";
        return b.serializationOnly ? "serialization-only" : "diff";
    }

    private static CreateReport reportFor(Path patch, long patchSize,
            String strategy, Built b, Map<String, Object> manifest,
            java.util.List<String> warnings) {
        double savedRatio = 1.0 - (double) patchSize / b.targetView.uncompressedTotal();
        return new CreateReport(patch, patchSize, b.targetView.uncompressedTotal(),
                savedRatio, strategy, b.adds, b.removes, b.replaces, b.nestedCount,
                b.serializationOnly || b.metadataOnly, false, b.strippedCount,
                manifestBaseSetDigest(manifest), manifestTargetSetDigest(manifest), warnings);
    }

    /**
     * §5.2 classpath.idx / layers.idx create-stage normalization (root only).
     * Index-staleness without {@code --fix-derived} fails with
     * {@code NAP-LAYOUT-INVALID} (hint: --fix-derived / --drop-layers); all
     * rewrites land as ordinary replace/remove ops.
     */
    private void normalizeIndexes(Path base, Built b, StagingBlobStore allBlobs,
            Options options) throws IOException {
        var tAttrs = SpringBootLayouts.manifestAttrs(b.targetView);
        var bAttrs = SpringBootLayouts.manifestAttrs(b.baseView);
        boolean war = SpringBootLayouts.BOOT_WAR.equals(b.targetLayout);
        String libRoot = stripSlash(tAttrs.getOrDefault(SpringBootLayouts.ATTR_LIB,
                war ? "WEB-INF/lib/" : "BOOT-INF/lib/"));

        // ---- layers.idx ----
        String layersIdx = SpringBootLayouts.LAYERS_IDX;
        boolean baseLayers = b.baseView.entry(layersIdx) != null;
        boolean targetLayers = b.targetView.entry(layersIdx) != null;
        if (targetLayers && options.dropLayers()) {
            b.ops.add(new Op("remove", layersIdx, null, null, null, false, Map.of()));
            b.removes++;
            byte[] cleaned = manifestWithoutAttr(
                    b.targetView.entryBytes("META-INF/MANIFEST.MF"),
                    SpringBootLayouts.ATTR_LAYERS_INDEX);
            String sha = shaHex(cleaned);
            allBlobs.put(sha, new java.io.ByteArrayInputStream(cleaned));
            b.blobDigests.add(sha);
            b.ops.add(new Op("replace", "META-INF/MANIFEST.MF", null,
                    new EntryRef(sha, sha), null, false, Map.of()));
            b.replaces++;
        } else if (baseLayers || targetLayers) {
            String oldText = baseLayers
                    ? new String(b.baseView.entryBytes(layersIdx), StandardCharsets.UTF_8)
                    : null;
            String newText = targetLayers
                    ? new String(b.targetView.entryBytes(layersIdx), StandardCharsets.UTF_8)
                    : null;
            boolean staleExplicit = newText != null && newText.lines()
                    .anyMatch(l -> {
                        String t = l.stripTrailing();
                        if (t.startsWith("- \"") && t.endsWith("\"") && !t.endsWith("\":")) {
                            String p = SpringBootLayouts.unquote(t.substring(2, t.length() - 1));
                            return !p.endsWith("/") && b.targetView.entry(p) == null;
                        }
                        return false;
                    });
            if (staleExplicit) {
                if (options.dropLayers()) {
                    b.ops.add(new Op("remove", layersIdx, null, null, null, false, Map.of()));
                    b.removes++;
                } else if (options.fixDerived()) {
                    String rewritten = io.nop.artifactpatch.core.layout.IndexNormalizer.rewriteLayersIndex(newText, p -> b.targetView.entry(p) != null);
                    if (!rewritten.equals(newText)) {
                        String sha = shaHex(rewritten.getBytes(StandardCharsets.UTF_8));
                        allBlobs.put(sha, new java.io.ByteArrayInputStream(
                                rewritten.getBytes(StandardCharsets.UTF_8)));
                        b.blobDigests.add(sha);
                        b.ops.add(new Op("replace", layersIdx, null,
                                new EntryRef(sha, sha), null, false, Map.of()));
                        b.replaces++;
                    }
                } else {
                    throw new ArtifactPatchException(ArtifactPatchErrors.LAYOUT_INVALID,
                            "layers.idx references stale entries; use --drop-layers "
                                    + "or --fix-derived").param("path", layersIdx);
                }
            }
        }

        // ---- classpath.idx ----
        String cpIdx = SpringBootLayouts.CLASSPATH_IDX;
        String oldCp = b.baseView.entry(cpIdx) == null
                ? null : new String(b.baseView.entryBytes(cpIdx), StandardCharsets.UTF_8);
        String newCp = b.targetView.entry(cpIdx) == null
                ? null : new String(b.targetView.entryBytes(cpIdx), StandardCharsets.UTF_8);
        var oldList = oldCp == null ? List.<String>of()
                : SpringBootLayouts.parseQuotedLines(oldCp, "classpath.idx");
        List<String> finalJars = new ArrayList<>();
        for (EntryRecord e : b.targetView.entries())
            if (e.path().startsWith(libRoot + "/") && e.path().endsWith(".jar")
                    && !e.isNested() == false)
                finalJars.add(e.path());
        finalJars.sort((x, y) -> ContainerView.compareUtf8(x, y));
        var oldSet = new java.util.TreeSet<>(oldList);
        var newSet = new java.util.TreeSet<>(finalJars);
        boolean stale = !oldSet.equals(newSet) || (newCp == null && !finalJars.isEmpty()
                && oldCp != null);
        if (!stale)
            return;
        if (!options.fixDerived())
            throw new ArtifactPatchException(ArtifactPatchErrors.LAYOUT_INVALID,
                    "classpath.idx does not match the final lib set; use --fix-derived")
                    .param("path", cpIdx);
        Map<String, io.nop.artifactpatch.core.layout.IndexNormalizer.Coordinate> coords =
                new LinkedHashMap<>();
        for (String jar : finalJars) {
            Path coordSource = b.baseView.entry(jar) != null
                    ? extractEntry(base, jar)
                    : extractEntry(b.targetView.sourceFile(), jar);
            try {
                coords.put(jar, io.nop.artifactpatch.core.layout.IndexNormalizer.coordinateOf(coordSource, jar));
            } finally {
                Files.deleteIfExists(coordSource);
            }
        }
        String rewritten = io.nop.artifactpatch.core.layout.IndexNormalizer.rebuildClasspathIndex(oldCp, finalJars, coords);
        if (rewritten.equals(newCp))
            return; // rewrite converges with the existing text
        String sha = shaHex(rewritten.getBytes(StandardCharsets.UTF_8));
        allBlobs.put(sha, new java.io.ByteArrayInputStream(
                rewritten.getBytes(StandardCharsets.UTF_8)));
        b.blobDigests.add(sha);
        if (b.targetView.entry(cpIdx) != null) {
            b.ops.add(new Op("replace", cpIdx, null, new EntryRef(sha, sha), null, false,
                    Map.of()));
            b.replaces++;
        } else {
            b.ops.add(new Op("add", cpIdx, null, new EntryRef(sha, sha), null, false, Map.of()));
            b.adds++;
        }
    }

    private static String stripSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    /** §5.6: removes signature files and manifest digest sections from a copy. */
    public static Stripped stripSignatures(Path target) throws IOException {
        int count = 0;
        Path out = Files.createTempFile("njp-strip-", ".jar");
        try (ZipFile zf = new ZipFile(target.toFile(), StandardCharsets.UTF_8);
             ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(out),
                     StandardCharsets.UTF_8)) {
            var e = zf.entries();
            while (e.hasMoreElements()) {
                ZipEntry ze = e.nextElement();
                String n = ze.getName();
                if (isSignatureFile(n)) {
                    count++;
                    continue;
                }
                if (n.equals("META-INF/MANIFEST.MF")) {
                    byte[] cleaned = manifestWithoutAttr(
                            ArtifactPatchContainerReader.readBounded(zf, ze, io.nop.artifactpatch.core.Limits.MAX_MANIFEST_BYTES), null);
                    int method = ze.getMethod() == java.util.zip.ZipEntry.STORED
                            ? java.util.zip.ZipEntry.STORED : ZipEntry.DEFLATED;
                    long time = ze.getTime();
                    JarSplicer.writeEntry(zos, n, cleaned, method, time);
                    continue;
                }
                // streaming copy: content/method/time preserved, no buffering
                JarSplicer.writeEntry(zos, n, ze.getTime(), ze.getMethod(),
                        () -> zf.getInputStream(ze));
            }
        }
        return new Stripped(out, count);
    }

    public record Stripped(Path path, int count) {
    }

    public static boolean isSignatureFile(String name) {
        String u = name.toUpperCase(java.util.Locale.ROOT);
        return u.startsWith("META-INF/") && (u.endsWith(".SF") || u.endsWith(".RSA")
                || u.endsWith(".DSA") || u.endsWith(".EC"));
    }

    /**
     * Removes manifest per-entry digest sections (and any attribute whose name
     * contains "-Digest", or the named attribute) so signed-jar manifests stay
     * consistent after stripping.
     */
    static byte[] manifestWithoutAttr(byte[] manifestBytes, String attrName) {
        String text = new String(manifestBytes, StandardCharsets.UTF_8);
        String[] sections = text.split("\r\n\r\n|\n\n");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < sections.length; i++) {
            String section = sections[i];
            StringBuilder keep = new StringBuilder();
            for (String line : section.split("\r?\n")) {
                if (line.contains("-Digest"))
                    continue;
                if (attrName != null && line.startsWith(attrName + ":"))
                    continue;
                keep.append(line).append("\r\n");
            }
            if (keep.length() > 0 && (i == 0 || keep.toString().contains("Name:"))) {
                out.append(keep).append("\r\n");
            }
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Builds one artifact (root or nested child) and recurses into changed
     * nested jars. Child artifacts are appended to {@code children}; their
     * carrier blobs are merged into {@code allBlobs} (global blob table).
     */
    private Built buildArtifact(Path base, Path target, String id, String entryPath,
            int depth, Options options, List<Map<String, Object>> children,
            StagingBlobStore allBlobs, List<Path> replayFiles) throws IOException {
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
        SpringBootLayouts.validate(b.baseLayout, b.baseView, baseAttrs, options.strictLayout());
        SpringBootLayouts.validate(b.targetLayout, b.targetView, targetAttrs,
                options.strictLayout());
        if (!b.baseLayout.equals(b.targetLayout))
            throw new ArtifactPatchException(ArtifactPatchErrors.LAYOUT_INVALID,
                    "base and target layouts differ").param("base", b.baseLayout)
                    .param("target", b.targetLayout);

        long diffCost = 0;        // §5.5/§5.6 create normalization: strip signatures produces the effective
        // target before diffing (explicit user request; all changes become ops)
        if (depth == 0 && options.stripSignatures()) {
            Stripped stripped = stripSignatures(target);
            b.strippedCount = stripped.count();
            try {
            return buildArtifact(base, stripped.path(), id, entryPath, depth,
                    new Options(options.allowLarger(), options.preferReplaceAll(),
                            options.dryRun(), options.noRecursive(),
                            options.strictLayout(), options.fixDerived(),
                            options.dropLayers(), false, options.forceStored(),
                            options.strategyConfig(), options.upgradeMode()),
                    children, allBlobs, replayFiles);
            } finally {
                Files.deleteIfExists(stripped.path());
            }
        }

        for (EntryRecord te : b.targetView.entries()) {
            EntryRecord be = b.baseView.entry(te.path());
            // --stored forcing (§5.8): encoded in the v1 op `stored` flag so
            // apply reproduces the write decision byte-for-byte
            boolean storedForced = options.forceStored() && depth == 0;
            if (be == null && te.isNested()) {
                // added nested archive: expressed as a base-less child
                // artifact referenced by a nested op (§4.3: a plain add is a
                // FILE entry with raw == logical, never a nested archive)
                String childId = id + "!/" + te.path();
                Path childFile = extractEntry(target, te.path());
                try {
                    Path childReplay = addNewNestedArchive(childFile, childId, te.path(),
                            b.ops, children, allBlobs, replayFiles,
                            te.method() == java.util.zip.ZipEntry.STORED || storedForced);
                    b.nestedChildren.put(te.path(), childReplay);
                } finally {
                    Files.deleteIfExists(childFile);
                }
                b.nestedCount++;
                diffCost += deflateCost(b.targetView.openEntry(te.path()));
            } else if (be == null) {
                allBlobs.put(te.rawSha256(), b.targetView.openEntry(te.path()));
                b.blobDigests.add(te.rawSha256());
                b.ops.add(new Op("add", te.path(), null,
                        new EntryRef(te.rawSha256(), te.logical()), null, storedForced,
                        Map.of()));
                b.adds++;
                diffCost += deflateCost(b.targetView.openEntry(te.path()));
            } else if (!be.logical().equals(te.logical())) {
                // no depth softening: depth beyond Limits.MAX_DEPTH is rejected
                // by JarScanner with NAP-LIMIT-DEPTH (design §3.7), uniformly on
                // the create and apply paths (plan 2669 Phase 1)
                // §6.4 strategy pinning (plan 2669 Phase 4): an explicit rule
                // overrides both the cost decision and global switches such as
                // --no-recursive (config rules > global switches > auto).
                StrategyConfig.Strategy pinned = options.strategyConfig() == null ? null
                        : options.strategyConfig().strategyFor(te.path());
                if (pinned == StrategyConfig.Strategy.REPLACE_ALL)
                    throw new ArtifactPatchException(ArtifactPatchErrors.POLICY_VIOLATION,
                            "replace-all may only be pinned for the artifact root path")
                            .param("path", te.path()).param("artifact", id);
                if (pinned == StrategyConfig.Strategy.NESTED && !te.isNested())
                    throw new ArtifactPatchException(ArtifactPatchErrors.POLICY_VIOLATION,
                            "strategy nested pinned for an entry that is not a nested archive")
                            .param("path", te.path()).param("artifact", id);
                boolean nested = te.isNested()
                        && (!options.noRecursive()
                                || pinned == StrategyConfig.Strategy.NESTED);
                if (nested) {
                    nestedOrReplace(base, target, be, te, id, depth, pinned, options, b,
                            children, allBlobs, replayFiles);
                } else {
                    allBlobs.put(te.rawSha256(), b.targetView.openEntry(te.path()));
                    b.blobDigests.add(te.rawSha256());
                    b.ops.add(new Op("replace", te.path(),
                            new EntryRef(be.rawSha256(), be.logical()),
                            new EntryRef(te.rawSha256(), te.logical()), null, storedForced,
                            Map.of()));
                    b.replaces++;
                    diffCost += deflateCost(b.targetView.openEntry(te.path()));
                }
            } else if (!be.rawSha256().equals(te.rawSha256())) {
                allBlobs.put(te.rawSha256(), b.targetView.openEntry(te.path()));
                b.blobDigests.add(te.rawSha256());
                b.ops.add(new Op("replace", te.path(), new EntryRef(be.rawSha256(), be.logical()),
                        new EntryRef(te.rawSha256(), te.logical()), null, storedForced,
                        Map.of()));
                b.replaces++;
                b.serializationOnly = true;
                diffCost += deflateCost(b.targetView.openEntry(te.path()));
            }
        }
        for (EntryRecord be : b.baseView.entries())
            if (b.targetView.entry(be.path()) == null) {
                if (options.strategyConfig() != null && options.strategyConfig()
                        .deleteFor(be.path()) == StrategyConfig.Delete.DENY)
                    throw new ArtifactPatchException(ArtifactPatchErrors.POLICY_VIOLATION,
                            "strategy config denies deletion of an entry the diff removes")
                            .param("path", be.path()).param("artifact", id);
                b.ops.add(new Op("remove", be.path(), new EntryRef(be.rawSha256(), be.logical()),
                        null, null, false, Map.of()));
                b.removes++;
            }

        // §5.2 create-stage index normalization (root only; all results are ops)
        if (depth == 0 && (SpringBootLayouts.BOOT_JAR.equals(b.targetLayout)
                || SpringBootLayouts.BOOT_WAR.equals(b.targetLayout)))
            normalizeIndexes(base, b, allBlobs, options);

        // §6.5 artifact-level strategy
        String targetRaw = streamSha256(target);
        long fullCost = deflateCost(Files.newInputStream(target));
        boolean metadataOnly = b.ops.isEmpty() && !b.baseView.fileRawSha256().equals(targetRaw);
        boolean replaceAll = options.preferReplaceAll() || metadataOnly
                || (diffCost + (long) OP_OVERHEAD * b.ops.size() >= fullCost);
        // §6.4 artifact-level pinning: an explicit replace-all rule overrides
        // the cost decision. --mode=upgrade rejects replace-all in every form
        // (pinned, switch-driven or cost-based): an upgrade package must not
        // rewrite unlisted entries (NJ-POLICY adjudication, plan 2669 Phase 4).
        StrategyConfig.Strategy rootPinned = options.strategyConfig() == null ? null
                : options.strategyConfig().strategyFor("");
        if (options.upgradeMode()) {
            if (options.preferReplaceAll()
                    || rootPinned == StrategyConfig.Strategy.REPLACE_ALL || replaceAll)
                throw new ArtifactPatchException(ArtifactPatchErrors.POLICY_VIOLATION,
                        "replace-all is disabled in --mode=upgrade: an upgrade package "
                                + "replaces only the listed files and leaves unlisted files "
                                + "untouched").param("artifact", id);
        } else {
            if (rootPinned == StrategyConfig.Strategy.REPLACE_ALL)
                replaceAll = true;
        }
        if (replaceAll) {
            b.ops.clear();
            b.ops.add(new Op("replace-all", null, null,
                    new EntryRef(targetRaw, LogicalDigester.containerLogical(b.targetView)),
                    null, false, Map.of()));
            // replace-all is exclusive: no other blobs may remain — but only for
            // the root build. Nested-child builds share the parent's global blob
            // table; clearing it would orphan blobs already referenced by parent
            // ops (plan 2669 Phase 5 merge re-diff exposure). Child-owned blobs
            // are rolled back by nestedOrReplace's add-since-snapshot logic.
            b.blobDigests.clear();
            if (depth == 0)
                allBlobs.clear();
            allBlobs.put(targetRaw, Files.newInputStream(target));
            b.blobDigests.add(targetRaw);
            b.adds = b.removes = b.replaces = b.nestedCount = 0;
            b.metadataOnly = metadataOnly;
        }

        // target.raw replay on the actual base bytes (§6.6-3). The writer
        // decides the compression method itself per §5.8 (plan 2669 Phase 3):
        // lib-root enforcement roots derive from targetLayout so create and
        // apply decide identically; --stored forces this artifact's
        // add/replace/nested entries STORED (top-level/root artifact only).
        List<String> libRoots = SpringBootLayouts.enforcementLibRoots(b.targetLayout);
        Path replay = JarSplicer.spliceStreamingFiles(base, b.ops, allBlobs::opener,
                b.nestedChildren, libRoots, depth == 0 && options.forceStored());
        replayFiles.add(replay);
        b.replayPath = replay;
        b.replayRaw = streamSha256(replay);
        String replayLogical = LogicalDigester.containerLogical(new JarScanner().scan(replay));
        String targetLogical = LogicalDigester.containerLogical(b.targetView);
        if (!replayLogical.equals(targetLogical))
            throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                    "replayed logical differs from effective target (generator bug)")
                    .param("artifact", id).param("replay", replayLogical)
                    .param("target", targetLogical);
        return b;
    }

    /**
     * Builds the child artifact for a nested archive that is new on the
     * archive side (absent from the base container): every contained FILE
     * entry becomes an add op, contained nested archives recurse as nested
     * ops of base-less child artifacts. The child's declared target.raw is
     * the deterministic empty-base replay shared with the apply side
     * ({@code DirPatchApplier.materializeNew}); the nested op carries base ==
     * null and the §5.8 stored flag so apply reproduces the write decision.
     *
     * @return the child's replay file (registered by the caller as the parent
     *         splice's nested child bytes)
     */
    private Path addNewNestedArchive(Path archive, String childId, String entryPath,
            List<Op> parentOps, List<Map<String, Object>> children,
            StagingBlobStore allBlobs, List<Path> replayFiles, boolean storedFlag)
            throws IOException {
        ContainerView view = new JarScanner().scan(archive);
        if (view.entries().isEmpty())
            throw new ArtifactPatchException(ArtifactPatchErrors.NESTED_INVALID,
                    "added nested archive has no entries").param("path", entryPath);
        List<Op> childOps = new ArrayList<>();
        for (EntryRecord e : view.entries()) {
            if (e.isNested()) {
                String grandId = childId + "!/" + e.path();
                Path grandArchive = extractEntry(archive, e.path());
                try {
                    addNewNestedArchive(grandArchive, grandId, e.path(), childOps,
                            children, allBlobs, replayFiles, false);
                } finally {
                    Files.deleteIfExists(grandArchive);
                }
            } else {
                allBlobs.put(e.rawSha256(), view.openEntry(e.path()));
                childOps.add(new Op("add", e.path(), null,
                        new EntryRef(e.rawSha256(), e.logical()), null, false, Map.of()));
            }
        }
        // byId over the grandchildren already assembled for this child subtree
        Map<String, io.nop.artifactpatch.core.manifest.Artifact> byId = new LinkedHashMap<>();
        for (Map<String, Object> m : children)
            if (((String) m.get("id")).startsWith(childId))
                byId.put((String) m.get("id"), DirPatchCreator.artifactFromMap(m));
        Path replay = io.nop.artifactpatch.core.applier.DirPatchApplier.materializeNew(childOps, allBlobs::opener, byId);
        replayFiles.add(replay);
        String replayRaw = streamSha256(replay);
        String replayLogical = LogicalDigester.containerLogical(new JarScanner().scan(replay));
        String targetLogical = LogicalDigester.containerLogical(view);
        if (!replayLogical.equals(targetLogical))
            throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                    "replayed logical differs from effective target (generator bug)")
                    .param("artifact", childId).param("replay", replayLogical)
                    .param("target", targetLogical);
        children.add(newArchiveChildMap(childId, entryPath, childOps,
                new EntryRef(replayRaw, replayLogical)));
        parentOps.add(new Op("nested", entryPath, null,
                new EntryRef(replayRaw, replayLogical), childId, storedFlag, Map.of()));
        return replay;
    }

    /** Base-less child artifact map (mirrors the dir-side child map shape). */
    private static Map<String, Object> newArchiveChildMap(String id, String entryPath,
            List<Op> ops, EntryRef target) {
        Map<String, Object> m = new TreeMap<>();
        m.put("id", id);
        m.put("path", entryPath.substring(entryPath.lastIndexOf('/') + 1));
        m.put("kind", "jar");
        m.put("baseLayout", null);
        m.put("targetLayout", "unknown");
        m.put("parent", id.substring(0, id.lastIndexOf("!/")));
        m.put("entryPath", entryPath);
        m.put("base", null);
        m.put("target", new TreeMap<>(Map.of("raw", target.raw(), "logical",
                target.logical())));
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
            if (op.artifactId() != null)
                om.put("artifact", op.artifactId());
            // v2 write-method decision record (§5.8): nested = target-method
            // precedence, add/replace = --stored forcing. v2 manifests never
            // carry the legacy v1 `stored` flag (plan 2670 Phase 2).
            if ("add".equals(op.op()) || "replace".equals(op.op())
                    || "nested".equals(op.op()))
                om.put("method", op.stored() ? "STORED" : "DEFLATED");
            opMaps.add(om);
        }
        m.put("ops", opMaps);
        return m;
    }

    /** §6.4 nested cost choice: child patch vs whole-entry replace. */
    private void nestedOrReplace(Path baseFile, Path targetFile, EntryRecord be, EntryRecord te,
            String parentId, int depth, StrategyConfig.Strategy pinned, Options options,
            Built parent,
            List<Map<String, Object>> children, StagingBlobStore allBlobs,
            List<Path> replayFiles)
            throws IOException {
        Path baseChild = extractEntry(baseFile, be.path());
        Path targetChild = extractEntry(targetFile, te.path());
        try {
            String childId = parentId + "!/" + te.path();
            int childrenBefore = children.size();
            java.util.Set<String> blobsBefore = new java.util.HashSet<>(allBlobs.digests());
            Built child = buildArtifact(baseChild, targetChild, childId, te.path(), depth + 1,
                    options, children, allBlobs, replayFiles);
            long childCost = deflateCostSum(child.blobDigests, allBlobs)
                    + (long) OP_OVERHEAD * child.ops.size()
                    + OP_OVERHEAD;
            long fullCost = deflateCost(parent.targetView.openEntry(te.path()));
            boolean forceReplace = pinned == StrategyConfig.Strategy.REPLACE;
            boolean forceNested = pinned == StrategyConfig.Strategy.NESTED;
            if (forceNested || (!forceReplace && childCost < fullCost)) {
                // nested op: bytes are rebuilt by the child artifact (not a parent
                // blob). §5.8 method decision: the parent-level target entry's
                // actual method takes precedence, recorded in op.stored so apply
                // reproduces it; lib-root enforcement is writer-side (§5.8 table).
                parent.ops.add(new Op("nested", te.path(),
                        new EntryRef(be.rawSha256(), be.logical()),
                        new EntryRef(child.replayRaw, te.logical()), child.id,
                        te.method() == java.util.zip.ZipEntry.STORED
                                || (options.forceStored() && depth == 0),
                        Map.of()));
                parent.nestedCount++;
                parent.nestedChildren.put(te.path(), child.replayPath);
                children.add(artifactMap(child, child.deployPath));
            } else {
                // whole-entry replace: the speculatively built child subtree is
                // discarded — its ops/artifacts and blobs must not leak into the
                // patch as orphans (plan 2669 Phase 4, strategy replace pinning)
                children.subList(childrenBefore, children.size()).clear();
                java.util.Set<String> added = new java.util.HashSet<>(allBlobs.digests());
                added.removeAll(blobsBefore);
                for (String digest : added)
                    allBlobs.remove(digest);
                allBlobs.put(te.rawSha256(), parent.targetView.openEntry(te.path()));
                parent.blobDigests.add(te.rawSha256());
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
            StagingBlobStore allBlobs, String targetRaw, String rootPath) throws IOException {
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
        for (String digest : allBlobs.digestsInWriterOrder())
            blobsOut.put(digest, allBlobs.size(digest));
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
        // §4.3 invariant: parent id = id up to the LAST "!/" separator (ids are
        // built as parentId + "!/" + entryPath, so this yields the true parent
        // at any nesting depth; depth-1 children derive "root")
        m.put("parent", b.id.equals("root") ? null
                : b.id.substring(0, b.id.lastIndexOf("!/")));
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
            // v2 write-method decision record: nested = §5.8 target-method
            // precedence; add/replace = --stored forcing (plan 2670 Phase 2;
            // the legacy v1 `stored` flag is never written anymore)
            if ("add".equals(op.op()) || "replace".equals(op.op())
                    || "nested".equals(op.op()))
                om.put("method", op.stored() ? "STORED" : "DEFLATED");
            ops.add(om);
        }
        m.put("ops", ops);
        return m;
    }

    /** Public projection of one nested child artifact build (plan 2669 Phase 2:
     * directory containers reuse the archive rebuild path for changed nested
     * archives). The child artifact map is appended to {@code children} and its
     * blobs merged into {@code allBlobs} exactly like the jar-side recursion. */
    public record NestedChild(String id, List<Op> ops, String replayRaw,
            String baseRaw, String baseLogical, String targetLogical,
            int adds, int removes, int replaces, int nestedCount) {
    }

    /** Builds one nested jar child artifact (kind jar, parent = owner artifact). */
    public NestedChild buildNestedChild(Path baseChild, Path targetChild, String childId,
            String entryPath, List<Map<String, Object>> children,
            StagingBlobStore allBlobs, List<Path> replayFiles, Options options)
            throws IOException {
        Built child = buildArtifact(baseChild, targetChild, childId, entryPath, 1,
                options, children, allBlobs, replayFiles);
        children.add(artifactMap(child, targetChild.getFileName().toString()));
        return new NestedChild(child.id, child.ops, child.replayRaw,
                child.baseView.fileRawSha256(),
                LogicalDigester.containerLogical(child.baseView),
                LogicalDigester.containerLogical(child.targetView),
                child.adds, child.removes, child.replaces, child.nestedCount);
    }

    /** Extracts one entry's uncompressed bytes to a temp file. */
    static Path extractEntry(Path jar, String entryPath) throws IOException {        Path out = Files.createTempFile("njp-extract-", ".jar");
        try (ZipFile zf = new ZipFile(jar.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry ze = zf.getEntry(entryPath);
            if (ze == null)
                throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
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

    private static long deflateCostSum(java.util.Set<String> digests, StagingBlobStore blobs)
            throws IOException {
        long total = 0;
        for (String digest : digests)
            total += deflateCost(blobs.openStream(digest));
        return total;
    }

    /** Streaming deflate cost estimate (same raw Deflater parameters as before). */
    static long deflateCost(InputStream in) throws IOException {
        try (in) {
            java.util.zip.Deflater def = new java.util.zip.Deflater(6, true);
            byte[] inBuf = new byte[1 << 16];
            byte[] outBuf = new byte[1 << 16];
            long total = 0;
            try {
                int r;
                while ((r = in.read(inBuf)) != -1) {
                    def.setInput(inBuf, 0, r);
                    while (!def.needsInput())
                        total += def.deflate(outBuf);
                }
                def.finish();
                while (!def.finished())
                    total += def.deflate(outBuf);
            } finally {
                def.end();
            }
            return total;
        }
    }

    /** Whole-file SHA-256, streamed (design §7.11: no payload in heap). */
    static String streamSha256(Path p) throws IOException {
        java.security.MessageDigest md = LogicalDigester.sha256();
        try (InputStream in = Files.newInputStream(p)) {
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) != -1)
                md.update(buf, 0, r);
        }
        return LogicalDigester.bytesToHex(md.digest());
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
