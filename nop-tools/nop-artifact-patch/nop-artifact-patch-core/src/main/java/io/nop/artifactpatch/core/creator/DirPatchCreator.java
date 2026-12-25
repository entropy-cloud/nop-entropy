package io.nop.artifactpatch.core.creator;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.applier.DirPatchApplier;
import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.applier.PatchApplier.Mode;
import io.nop.artifactpatch.core.applier.PatchApplier.Options;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.container.PatchContainerWriter;
import io.nop.artifactpatch.core.container.StagingBlobStore;
import io.nop.artifactpatch.core.creator.PatchCreator.CreateReport;
import io.nop.artifactpatch.core.creator.PatchCreator.NestedChild;
import io.nop.artifactpatch.core.dir.DirLogicalDigester;
import io.nop.artifactpatch.core.dir.DirScanner;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.manifest.Artifact;
import io.nop.artifactpatch.core.manifest.EntryRef;
import io.nop.artifactpatch.core.manifest.ManifestParser;
import io.nop.artifactpatch.core.manifest.Op;
import io.nop.artifactpatch.core.manifest.PatchManifest;
import io.nop.artifactpatch.core.scanner.ContainerView;
import io.nop.artifactpatch.core.scanner.EntryRecord;
import io.nop.artifactpatch.core.scanner.JarScanner;
import io.nop.artifactpatch.core.splice.JarSplicer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Directory container patch creation (design §3.7/§6, plan 2669 Phase 2).
 * {@code create --base-tree --target-tree} produces a single {@code kind: dir}
 * root patch: FILE entries diff as add/remove/replace with blob payloads;
 * changed/added nested archives become nested sub-artifacts (archive rebuild
 * path); {@code replace-all} is rejected on dir artifacts (§3.7). Writer
 * output uses the shared manifest identity ({@code PatchManifest.FORMAT}) with
 * the current format version (v2) and op {@code method} field.
 */
public final class DirPatchCreator {
    /** create options (dir side). */
    public record Options(boolean dryRun, boolean preferReplaceAll,
            StrategyConfig strategyConfig, boolean upgradeMode) {
        public Options(boolean dryRun, boolean preferReplaceAll) {
            this(dryRun, preferReplaceAll, null, false);
        }

        public static Options defaults() {
            return new Options(false, false);
        }

        public static Options dryRunOptions() {
            return new Options(true, false);
        }

        public static Options withReplaceAll() {
            return new Options(false, true);
        }
    }

    /**
     * Creates a dir-container patch from {@code baseTree} to {@code targetTree}.
     * With {@code dryRun} the patch bytes are measured in a temp location and
     * {@code patchPath} is never written (§11).
     */
    public CreateReport create(Path baseTree, Path targetTree, Path patchPath,
            Options options) throws IOException {
        Path stageDir = Files.createTempDirectory("njp-dir-create-blobs-");
        List<Path> replayFiles = new ArrayList<>();
        try (StagingBlobStore allBlobs = new StagingBlobStore(stageDir)) {
            return createLocked(baseTree, targetTree, patchPath, options, allBlobs, replayFiles);
        } finally {
            for (Path p : replayFiles)
                Files.deleteIfExists(p);
        }
    }

    private CreateReport createLocked(Path baseTree, Path targetTree, Path patchPath,
            Options options, StagingBlobStore allBlobs, List<Path> replayFiles)
            throws IOException {
        DirScanner scanner = new DirScanner();
        List<DirLogicalDigester.DirIdEntry> baseIds = scanner.scanIdentity(baseTree);
        List<DirLogicalDigester.DirIdEntry> targetIds = scanner.scanIdentity(targetTree);
        Map<String, DirLogicalDigester.DirIdEntry> baseMap = new LinkedHashMap<>();
        for (var e : baseIds)
            baseMap.put(e.relativePath(), e);
        Map<String, DirLogicalDigester.DirIdEntry> targetMap = new LinkedHashMap<>();
        for (var e : targetIds)
            targetMap.put(e.relativePath(), e);

        List<Op> ops = new ArrayList<>();
        List<Map<String, Object>> children = new ArrayList<>();
        int adds = 0, removes = 0, replaces = 0, nestedCount = 0;

        for (var te : targetIds) {
            var be = baseMap.get(te.relativePath());
            if (options.preferReplaceAll())
                throw replaceAllRejected();
            StrategyConfig.Strategy pinned = options.strategyConfig() == null ? null
                    : options.strategyConfig().strategyFor(te.relativePath());
            if (pinned == StrategyConfig.Strategy.REPLACE_ALL)
                throw new ArtifactPatchException(ArtifactPatchErrors.POLICY_VIOLATION,
                        "replace-all is not allowed on dir artifacts (design §3.7)")
                        .param("path", te.relativePath());
            if (be == null) {
                if (te.nested()) {
                    if (pinned == StrategyConfig.Strategy.REPLACE)
                        throw new ArtifactPatchException(ArtifactPatchErrors.POLICY_VIOLATION,
                                "strategy replace pinned for a nested archive: dir artifacts "
                                        + "cannot whole-blob replace nested archives (design §3.7)")
                                .param("path", te.relativePath());
                    buildNewArchiveChild(targetTree.resolve(te.relativePath()),
                            "root!/" + te.relativePath(), te.relativePath(), children,
                            allBlobs, ops);
                    nestedCount++;
                } else {
                    allBlobs.put(te.raw(),
                            Files.newInputStream(targetTree.resolve(te.relativePath())));
                    ops.add(new Op("add", te.relativePath(), null,
                            new EntryRef(te.raw(), te.logical()), null, false, Map.of()));
                    adds++;
                }
            } else if (!be.raw().equals(te.raw()) || !be.logical().equals(te.logical())) {
                if (te.nested()) {
                    if (pinned == StrategyConfig.Strategy.REPLACE)
                        throw new ArtifactPatchException(ArtifactPatchErrors.POLICY_VIOLATION,
                                "strategy replace pinned for a nested archive: dir artifacts "
                                        + "cannot whole-blob replace nested archives (design §3.7)")
                                .param("path", te.relativePath());
                    Path baseChild = Files.createTempFile("njp-dir-child-base-", ".jar");
                    Path targetChild = Files.createTempFile("njp-dir-child-target-", ".jar");
                    try {
                        Files.copy(baseTree.resolve(te.relativePath()), baseChild,
                                StandardCopyOption.REPLACE_EXISTING);
                        Files.copy(targetTree.resolve(te.relativePath()), targetChild,
                                StandardCopyOption.REPLACE_EXISTING);
                        NestedChild child = new PatchCreator().buildNestedChild(baseChild,
                                targetChild, "root!/" + te.relativePath(), te.relativePath(),
                                children, allBlobs, replayFiles,
                                new PatchCreator.Options(false, false,
                                        false, false, false, false, false, false, false,
                                        options.strategyConfig(), options.upgradeMode()));
                        ops.add(new Op("nested", te.relativePath(),
                                new EntryRef(be.raw(), be.logical()),
                                new EntryRef(child.replayRaw(), te.logical()), child.id(),
                                false, Map.of()));
                        nestedCount++;
                    } finally {
                        Files.deleteIfExists(baseChild);
                        Files.deleteIfExists(targetChild);
                    }
                } else {
                    if (pinned == StrategyConfig.Strategy.NESTED)
                        throw new ArtifactPatchException(ArtifactPatchErrors.POLICY_VIOLATION,
                                "strategy nested pinned for a non-nested file")
                                .param("path", te.relativePath());
                    allBlobs.put(te.raw(),
                            Files.newInputStream(targetTree.resolve(te.relativePath())));
                    ops.add(new Op("replace", te.relativePath(),
                            new EntryRef(be.raw(), be.logical()),
                            new EntryRef(te.raw(), te.logical()), null, false, Map.of()));
                    replaces++;
                }
            }
        }
        for (var be : baseIds)
            if (!targetMap.containsKey(be.relativePath())) {
                if (options.strategyConfig() != null && options.strategyConfig()
                        .deleteFor(be.relativePath()) == StrategyConfig.Delete.DENY)
                    throw new ArtifactPatchException(ArtifactPatchErrors.POLICY_VIOLATION,
                            "strategy config denies deletion of a file the diff removes")
                            .param("path", be.relativePath());
                ops.add(new Op("remove", be.relativePath(),
                        new EntryRef(be.raw(), be.logical()), null, null, false, Map.of()));
                removes++;
            }

        String baseLogical = DirLogicalDigester.dirLogical(baseIds);
        String baseRaw = DirLogicalDigester.dirRaw(baseIds);
        String targetLogical = DirLogicalDigester.dirLogical(targetIds);
        String targetRaw = DirLogicalDigester.dirRaw(targetIds);
        String dirName = baseTree.getFileName().toString();

        // assemble manifest (root kind dir + jar children), self-validate
        Map<String, Object> manifest = assembleManifest(ops, children, allBlobs,
                new EntryRef(baseRaw, baseLogical), new EntryRef(targetRaw, targetLogical),
                dirName);
        byte[] manifestBytes = io.nop.artifactpatch.core.json.CanonicalJson.write(manifest);
        ManifestParser.parse(manifestBytes);

        PatchContainerWriter writer = new PatchContainerWriter();
        // §6.6-5 self-check analogue: the freshly built patch must survive a
        // dry-run apply on the actual base tree (no lock/journal/destination
        // writes — §11.2 commit-strategy injection)
        Path selfPatch = Files.createTempFile("njp-dir-self-check-", ".nap");
        Path selfOutParent = Files.createTempDirectory("njp-dir-self-check-out-");
        try {
            writer.writeTo(manifestBytes, null, allBlobs, selfPatch, true);
            try (var container = new ArtifactPatchContainerReader().read(selfPatch)) {
                new DirPatchApplier().applyDir(container, baseTree,
                        selfOutParent.resolve("out"),
                        PatchApplier.Options.dryRun(Mode.LOGICAL), false);
            }
        } finally {
            Files.deleteIfExists(selfPatch);
            deleteTree(selfOutParent);
        }

        if (options.dryRun()) {
            if (Files.exists(patchPath))
                throw new ArtifactPatchException(ArtifactPatchErrors.OUTPUT_EXISTS,
                        "output already exists").param("path", patchPath.toString());
            Path measure = Files.createTempFile("njp-dir-dryrun-", ".nap");
            try {
                writer.writeTo(manifestBytes, null, allBlobs, measure, true);
                return report(patchPath, Files.size(measure), targetTree, ops, adds,
                        removes, replaces, nestedCount, manifest,
                        upgradeWarnings(options, ops, children));
            } finally {
                Files.deleteIfExists(measure);
            }
        }

        writer.writeTo(manifestBytes, null, allBlobs, patchPath, false);
        return report(patchPath, Files.size(patchPath), targetTree, ops, adds, removes,
                replaces, nestedCount, manifest, upgradeWarnings(options, ops, children));
    }

    /**
     * Upgrade-package semantics (WI55, dir side): deletions stay allowed but
     * surface as explicit warnings in the create report (and on stderr by the
     * CLI); no delete is silently folded into the patch.
     */
    private static List<String> upgradeWarnings(Options options, List<Op> rootOps,
            List<Map<String, Object>> children) {
        if (!options.upgradeMode())
            return List.of();
        List<String> out = new ArrayList<>();
        for (Op op : rootOps)
            if ("remove".equals(op.op()))
                out.add("upgrade mode: file deleted: " + op.path() + " (artifact root)");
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

    private static ArtifactPatchException replaceAllRejected() {
        return new ArtifactPatchException(ArtifactPatchErrors.POLICY_VIOLATION,
                "replace-all is not allowed on a dir artifact (design §3.7)");
    }

    /**
     * Builds the child artifact for a nested archive that is new on the dir
     * side (absent from base): every contained FILE entry becomes an add op,
     * contained nested archives recurse as nested ops of base-less child
     * artifacts. The child target.raw is the deterministic empty-base replay
     * shared with the apply side ({@link DirPatchApplier#materializeNew}).
     *
     * @return the child artifact's replay raw digest (its declared target.raw)
     */
    private String buildNewArchiveChild(Path archive, String childId, String entryPath,
            List<Map<String, Object>> children, StagingBlobStore allBlobs,
            List<Op> parentOps) throws IOException {
        ContainerView view = new JarScanner().scan(archive);
        if (view.entries().isEmpty())
            throw new ArtifactPatchException(ArtifactPatchErrors.NESTED_INVALID,
                    "added nested archive has no entries; whole-entry blob replace "
                            + "is not permitted on dir artifacts").param("path", entryPath);
        List<Op> childOps = new ArrayList<>();
        for (EntryRecord e : view.entries()) {
            if (e.isNested()) {
                String grandId = childId + "!/" + e.path();
                Path grandArchive = Files.createTempFile("njp-dir-newchild-", ".jar");
                try {
                    try (java.io.InputStream in = view.openEntry(e.path())) {
                        Files.copy(in, grandArchive,
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                    buildNewArchiveChild(grandArchive, grandId, e.path(), children,
                            allBlobs, childOps);
                } finally {
                    Files.deleteIfExists(grandArchive);
                }
            } else {
                allBlobs.put(e.rawSha256(), view.openEntry(e.path()));
                childOps.add(new Op("add", e.path(), null,
                        new EntryRef(e.rawSha256(), e.logical()), null, false, Map.of()));
            }
        }
        String replayRaw = emptyBaseReplayRaw(childOps, children, allBlobs);
        String childLogical = LogicalDigester.containerLogical(view);
        children.add(childMap(childId, archive.getFileName().toString(), entryPath,
                childOps, new EntryRef(replayRaw, childLogical)));
        parentOps.add(new Op("nested", entryPath, null,
                new EntryRef(replayRaw, childLogical), childId, false, Map.of()));
        return replayRaw;
    }

    /**
     * Computes the empty-base replay raw for a base-less child artifact using
     * the same materialization the apply side uses (creator/applier byte
     * equality by construction).
     */
    private String emptyBaseReplayRaw(List<Op> childOps, List<Map<String, Object>> children,
            StagingBlobStore allBlobs) throws IOException {
        Map<String, Artifact> byId = new LinkedHashMap<>();
        for (Map<String, Object> m : children)
            byId.put((String) m.get("id"), artifactFromMap(m));
        Path replay = DirPatchApplier.materializeNew(childOps, allBlobs::opener, byId);
        try {
            return PatchCreator.streamSha256(replay);
        } finally {
            Files.deleteIfExists(replay);
        }
    }

    /** Rebuilds the manifest model Artifact from its canonical map (create side). */
    @SuppressWarnings("unchecked")
    static Artifact artifactFromMap(Map<String, Object> m) {
        List<Op> ops = new ArrayList<>();
        for (Object o : (List<?>) m.get("ops"))
            ops.add(opFromMap((Map<String, Object>) o));
        Map<String, Object> target = (Map<String, Object>) m.get("target");
        return new Artifact((String) m.get("id"), (String) m.get("path"),
                (String) m.get("kind"), (String) m.get("baseLayout"),
                (String) m.get("targetLayout"), (String) m.get("parent"),
                (String) m.get("entryPath"), null,
                new EntryRef((String) target.get("raw"), (String) target.get("logical")),
                List.copyOf(ops), m);
    }

    private static Op opFromMap(Map<String, Object> m) {
        EntryRef base = m.get("base") == null ? null
                : new EntryRef((String) ((Map<?, ?>) m.get("base")).get("raw"),
                        (String) ((Map<?, ?>) m.get("base")).get("logical"));
        EntryRef target = m.get("target") == null ? null
                : new EntryRef((String) ((Map<?, ?>) m.get("target")).get("raw"),
                        (String) ((Map<?, ?>) m.get("target")).get("logical"));
        boolean stored = "STORED".equals(m.get("method"))
                || Boolean.TRUE.equals(m.get("stored"));
        return new Op((String) m.get("op"), (String) m.get("path"), base, target,
                (String) m.get("artifact"), stored, m);
    }

    private static Map<String, Object> childMap(String id, String path, String entryPath,
            List<Op> ops, EntryRef target) {
        Map<String, Object> m = new TreeMap<>();
        m.put("id", id);
        m.put("path", path);
        m.put("kind", "jar");
        m.put("baseLayout", null);
        m.put("targetLayout", "unknown");
        m.put("parent", id.substring(0, id.lastIndexOf("!/")));
        m.put("entryPath", entryPath);
        m.put("base", null);
        m.put("target", new TreeMap<>(Map.of("raw", target.raw(), "logical",
                target.logical())));
        m.put("ops", opMaps(ops));
        return m;
    }

    private static List<Object> opMaps(List<Op> ops) {
        List<Object> out = new ArrayList<>();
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
            // v2 write-method decision record (§5.8); see PatchCreator
            // artifactMap — the legacy v1 `stored` flag is never written.
            if ("add".equals(op.op()) || "replace".equals(op.op())
                    || "nested".equals(op.op()))
                om.put("method", op.stored() ? "STORED" : "DEFLATED");
            out.add(om);
        }
        return out;
    }

    private Map<String, Object> assembleManifest(List<Op> rootOps,
            List<Map<String, Object>> children, StagingBlobStore allBlobs,
            EntryRef base, EntryRef target, String dirName) throws IOException {
        Map<String, Object> rootM = new TreeMap<>();
        rootM.put("format", PatchManifest.FORMAT);
        rootM.put("formatVersion", (long) PatchManifest.CURRENT_VERSION);
        rootM.put("digestAlgorithm", PatchManifest.DIGEST_ALGORITHM);
        rootM.put("logicalModel", PatchManifest.LOGICAL_MODEL);
        rootM.put("writerProfile", JarSplicer.PROFILE_SPLICE);
        Map<String, Object> rootArtifact = new TreeMap<>();
        rootArtifact.put("id", "root");
        rootArtifact.put("path", dirName);
        rootArtifact.put("kind", "dir");
        rootArtifact.put("baseLayout", "unknown");
        rootArtifact.put("targetLayout", "unknown");
        rootArtifact.put("parent", null);
        rootArtifact.put("entryPath", null);
        rootArtifact.put("base", new TreeMap<>(Map.of("raw", base.raw(), "logical",
                base.logical())));
        rootArtifact.put("target", new TreeMap<>(Map.of("raw", target.raw(), "logical",
                target.logical())));
        rootArtifact.put("ops", opMaps(rootOps));
        List<Object> artifacts = new ArrayList<>();
        artifacts.add(rootArtifact);
        artifacts.addAll(children);
        rootM.put("artifacts", artifacts);
        Map<String, Object> blobsOut = new TreeMap<>();
        for (String digest : allBlobs.digestsInWriterOrder())
            blobsOut.put(digest, allBlobs.size(digest));
        rootM.put("blobs", blobsOut);
        String baseSet = LogicalDigester.setDigest(List.of(new LogicalDigester.SetMember(
                "root", dirName, "dir", "unknown", base.logical())));
        String targetSet = LogicalDigester.setDigest(List.of(new LogicalDigester.SetMember(
                "root", dirName, "dir", "unknown", target.logical())));
        rootM.put("baseSet", new TreeMap<>(Map.of("count", 1L, "digest", baseSet)));
        rootM.put("targetSet", new TreeMap<>(Map.of("count", 1L, "digest", targetSet)));
        return rootM;
    }

    private static CreateReport report(Path patch, long patchSize, Path targetTree,
            List<Op> ops, int adds, int removes, int replaces, int nestedCount,
            Map<String, Object> manifest, List<String> warnings) throws IOException {
        long targetSize;
        try (Stream<Path> s = Files.walk(targetTree)) {
            targetSize = s.filter(Files::isRegularFile).mapToLong(p -> {
                try {
                    return Files.size(p);
                } catch (IOException e) {
                    return 0L;
                }
            }).sum();
        }
        double savedRatio = targetSize == 0 ? 0.0
                : 1.0 - (double) patchSize / targetSize;
        return new CreateReport(patch, patchSize, targetSize, savedRatio, "diff",
                adds, removes, replaces, nestedCount, false, false, 0,
                manifestBaseSetDigest(manifest), manifestTargetSetDigest(manifest),
                warnings);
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

    private static void deleteTree(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best-effort cleanup of a temp self-check tree
                }
            });
        }
    }

    static String shaHex(byte[] data) {
        return LogicalDigester.bytesToHex(LogicalDigester.sha256().digest(data));
    }
}
