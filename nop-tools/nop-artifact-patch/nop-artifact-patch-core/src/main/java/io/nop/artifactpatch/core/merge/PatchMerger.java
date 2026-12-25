package io.nop.artifactpatch.core.merge;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.applier.DirPatchApplier;
import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.container.PatchContainerWriter;
import io.nop.artifactpatch.core.creator.DirPatchCreator;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.creator.StrategyConfig;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.dir.DirLogicalDigester;
import io.nop.artifactpatch.core.dir.DirScanner;
import io.nop.artifactpatch.core.manifest.Artifact;
import io.nop.artifactpatch.core.scanner.JarScanner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.stream.Stream;

/**
 * Multi-patch merge (design §12): applies input patches sequentially on a
 * private workspace derived from the actual base snapshot, then re-diffs from
 * the original base to the final workspace via PatchCreator / DirPatchCreator
 * to produce a single canonical patch. The base may be a jar (archive
 * container) or a directory tree ({@code kind: dir} container); patches whose
 * ops touch nested sub-artifacts inside the workspace apply through the
 * standard apply machinery (§12.1-4), intermediate blobs are dropped by the
 * final re-diff and input signatures are never inherited (§12.1-6).
 */
public final class PatchMerger {
    public record MergeResult(Path mergedPatch, long patchSize, int patchesApplied) {
    }

    /**
     * Merge options: strategy decisions for the final re-diff (design §12.1-5,
     * plan 2669 Phase 5) and the explicit trust escape for signed inputs.
     */
    public record Options(StrategyConfig strategyConfig, boolean upgradeMode,
            boolean trustPatch) {
        public static Options defaults() {
            return new Options(null, false, false);
        }
    }

    /**
     * Merges multiple patches against a base jar (§12.1).
     */
    public MergeResult merge(Path base, List<Path> patches, Path output, boolean allowLarger)
            throws IOException {
        return merge(base, patches, output, allowLarger, Options.defaults());
    }

    /**
     * Merges multiple patches against an archive or directory base with
     * explicit options (§12.1).
     */
    public MergeResult merge(Path base, List<Path> patches, Path output, boolean allowLarger,
            Options options) throws IOException {
        if (patches.isEmpty())
            throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                    "at least one input patch is required");

        // private workspace + session scratch, all inside one temp dir (§12.1-2)
        Path session = Files.createTempDirectory("njp-merge-");
        boolean dirBase = Files.isDirectory(base);
        Path workspace = dirBase ? session.resolve("workspace")
                : session.resolve("workspace.bin");
        if (dirBase)
            copyTree(base, workspace);
        else
            Files.copy(base, workspace, StandardCopyOption.REPLACE_EXISTING);

        try {
            for (Path patchFile : patches) {
                applyPatchToWorkspace(patchFile, workspace, dirBase, options, session);
            }

            // §12.1-5: re-diff original base vs final workspace → clean merged
            // patch; intermediate blobs are dropped and no signature is inherited
            Path mergedPatch = session.resolve("merged.njp");
            if (dirBase)
                new DirPatchCreator().create(base, workspace, mergedPatch,
                        new DirPatchCreator.Options(false, false,
                                options.strategyConfig(), options.upgradeMode()));
            else
                new PatchCreator().create(base, workspace, mergedPatch,
                        new PatchCreator.Options(allowLarger, false, false, false, false,
                                false, false, false, false, options.strategyConfig(),
                                options.upgradeMode()));

            Files.createDirectories(output.getParent());
            Files.move(mergedPatch, output, StandardCopyOption.REPLACE_EXISTING);
            return new MergeResult(output, Files.size(output), patches.size());
        } finally {
            deleteTree(session);
        }
    }

    /** Applies one input patch to the workspace with §12.1-3 state check. */
    private void applyPatchToWorkspace(Path patchFile, Path workspace, boolean dirBase,
            Options options, Path session) throws IOException {
        try (ArtifactPatchContainerReader.PatchContainer container = new ArtifactPatchContainerReader().read(patchFile)) {
            applyPatchToWorkspaceLocked(patchFile, workspace, dirBase, options, session,
                    container);
        }
    }

    private void applyPatchToWorkspaceLocked(Path patchFile, Path workspace, boolean dirBase,
            Options options, Path session, ArtifactPatchContainerReader.PatchContainer container) throws IOException {
        Artifact root = findRoot(container);

        if (dirBase != "dir".equals(root.kind()))
            throw new ArtifactPatchException(ArtifactPatchErrors.MERGE_CONFLICT,
                    "patch root kind does not match the base container kind")
                    .param("artifact", root.id()).param("kind", root.kind());

        // §12.1-1: signed inputs are rejected without an explicit trust escape;
        // the (verified-elsewhere) declarations and payload are then used and
        // the signature itself is never copied (§12.1-6)
        if (container.signatureBytes() != null) {
            if (!options.trustPatch())
                throw new ArtifactPatchException(ArtifactPatchErrors.SIGNATURE_UNVERIFIED,
                        "signed input patch requires an explicit trust decision")
                        .param("patch", patchFile.toString());
            patchFile = stripSignature(container, session);
        }

        if (dirBase)
            applyDirPatch(container, root, workspace);
        else
            applyArchivePatch(patchFile, root, workspace, session);
    }

    /** Archive side: state check on the workspace jar, then apply via applySet. */
    private void applyArchivePatch(Path patchFile, Artifact root, Path workspace, Path session)
            throws IOException {
        String wsLogical = LogicalDigester.containerLogical(new JarScanner().scan(workspace));
        String baseLogical = root.base() != null ? root.base().logical() : "";
        String targetLogical = root.target().logical();
        if (wsLogical.equals(targetLogical))
            return; // §12.1-3 idempotent skip (already applied by a prior input)
        if (!wsLogical.equals(baseLogical))
            throw mergeConflict(root, wsLogical, baseLogical, targetLogical);

        // nested sub-artifact ops apply through the standard apply machinery
        // (§12.1-4): materialize rebuilds children inside the workspace jar.
        // The output MUST live in the per-session temp dir (not the system temp
        // root): applySet derives its destination lock root from the output's
        // parent, and locking the shared system temp root would collide with any
        // concurrent apply on the same machine (false NJP-DEST-LOCKED).
        Path out = Files.createTempFile(session, "njp-merge-ws-out-", ".jar");
        Files.delete(out); // applySet requires a non-existing output
        try {
            new PatchApplier().applySet(patchFile, workspace, null, out,
                    PatchApplier.Options.logical(), false);
            if (Files.exists(out))
                Files.move(out, workspace, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(out);
        }
    }

    /** Dir side: state check on the workspace tree, then stage and swap. */
    private void applyDirPatch(ArtifactPatchContainerReader.PatchContainer container, Artifact root, Path workspace)
            throws IOException {
        List<DirLogicalDigester.DirIdEntry> ids = new DirScanner().scanIdentity(workspace);
        String wsLogical = DirLogicalDigester.dirLogical(ids);
        String baseLogical = root.base() != null ? root.base().logical() : "";
        String targetLogical = root.target().logical();
        if (wsLogical.equals(targetLogical))
            return; // §12.1-3 idempotent skip
        if (!wsLogical.equals(baseLogical))
            throw mergeConflict(root, wsLogical, baseLogical, targetLogical);

        // stage a copy of the workspace tree with this patch's ops applied
        // (nested child archives rebuild through the archive path), then swap
        Path staged = new DirPatchApplier().stageTree(container, workspace);
        deleteTree(workspace);
        try {
            Files.move(staged, workspace, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(staged, workspace, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static ArtifactPatchException mergeConflict(Artifact root, String workspace,
            String base, String target) {
        return new ArtifactPatchException(ArtifactPatchErrors.MERGE_CONFLICT,
                "workspace matches neither base nor target")
                .param("artifact", root.id())
                .param("workspace", workspace)
                .param("base", base)
                .param("target", target);
    }

    /**
     * Writes an unsigned copy of a signed container: per §12.1-6 only the
     * declarations and payload of a signed input are used, the envelope is
     * never carried into the merge application or the output.
     */
    private static Path stripSignature(ArtifactPatchContainerReader.PatchContainer container, Path session)
            throws IOException {
        Path unsigned = session.resolve("unsigned-input.njp");
        new PatchContainerWriter().writeTo(container.manifestBytes(), null,
                container.blobStore(), unsigned, true);
        return unsigned;
    }

    private Artifact findRoot(ArtifactPatchContainerReader.PatchContainer container) {
        for (Artifact a : container.manifest().artifacts())
            if (a.parent() == null)
                return a;
        throw new ArtifactPatchException(ArtifactPatchErrors.MERGE_CONFLICT,
                "patch has no root artifact");
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : s.toList()) {
                Path dst = to.resolve(from.relativize(p));
                if (Files.isDirectory(p)) {
                    Files.createDirectories(dst);
                } else {
                    Files.createDirectories(dst.getParent());
                    Files.copy(p, dst, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void deleteTree(Path dir) {
        if (!Files.exists(dir))
            return;
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best-effort temp session cleanup
                }
            });
        } catch (IOException ignored) {
            // same
        }
    }
}
