package io.nop.jarpatch.core.merge;

import io.nop.jarpatch.core.JarPatchErrors;
import io.nop.jarpatch.core.JarPatchException;
import io.nop.jarpatch.core.container.JarPatchContainerReader;
import io.nop.jarpatch.core.container.JarPatchContainerReader.PatchContainer;
import io.nop.jarpatch.core.digest.LogicalDigester;
import io.nop.jarpatch.core.manifest.Artifact;
import io.nop.jarpatch.core.scanner.ContainerView;
import io.nop.jarpatch.core.scanner.JarScanner;
import io.nop.jarpatch.core.splice.JarSplicer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * Multi-patch merge (design §12): applies input patches sequentially on a
 * private workspace derived from the base jar, then re-diffs from the original
 * base to the final workspace via PatchCreator to produce a single canonical patch.
 */
public final class PatchMerger {
    public record MergeResult(Path mergedPatch, long patchSize, int patchesApplied) {
    }

    /**
     * Merges multiple patches against a base jar (§12.1).
     */
    public MergeResult merge(Path base, List<Path> patches, Path output, boolean allowLarger)
            throws IOException {
        if (patches.isEmpty())
            throw new JarPatchException(JarPatchErrors.SCHEMA_INVALID,
                    "at least one input patch is required");

        // workspace: copy of base, modified by each patch in sequence
        Path workspace = Files.createTempFile("njp-merge-ws-", ".jar");
        Files.copy(base, workspace, StandardCopyOption.REPLACE_EXISTING);

        try {
            for (Path patchFile : patches) {
                applyPatchToWorkspace(patchFile, workspace);
            }

            // §12.1-5: re-diff original base vs final workspace → clean merged patch
            Path tmpDir = Files.createTempDirectory("njp-merge-out-");
            Path mergedPatch = tmpDir.resolve("merged.njp");
            new io.nop.jarpatch.core.creator.PatchCreator().create(
                    base, workspace, mergedPatch, new io.nop.jarpatch.core.creator.PatchCreator.Options(allowLarger, false));

            Files.createDirectories(output.getParent());
            Files.move(mergedPatch, output, StandardCopyOption.REPLACE_EXISTING);
            return new MergeResult(output, Files.size(output), patches.size());
        } finally {
            Files.deleteIfExists(workspace);
        }
    }

    /** Splices one patch's root ops onto the workspace with §12.1-3 state check. */
    private void applyPatchToWorkspace(Path patchFile, Path workspace) throws IOException {
        PatchContainer container = new JarPatchContainerReader().read(patchFile);
        Artifact root = findRoot(container);

        // scan current workspace state
        ContainerView ws = new JarScanner().scan(workspace);
        String wsLogical = LogicalDigester.containerLogical(ws);

        String baseLogical = root.base() != null ? root.base().logical() : "";
        String targetLogical = root.target().logical();
        if (!wsLogical.equals(baseLogical) && !wsLogical.equals(targetLogical))
            throw new JarPatchException(JarPatchErrors.MERGE_CONFLICT,
                    "workspace matches neither base nor target")
                    .param("artifact", root.id())
                    .param("workspace", wsLogical)
                    .param("base", baseLogical)
                    .param("target", targetLogical);

        // splice ops onto workspace
        Path newWs = JarSplicer.splice(workspace, root.ops(), container.blobs()::get);
        Files.move(newWs, workspace, StandardCopyOption.REPLACE_EXISTING);
    }

    private Artifact findRoot(JarPatchContainerReader.PatchContainer container) {
        for (Artifact a : container.manifest().artifacts())
            if (a.parent() == null)
                return a;
        throw new JarPatchException(JarPatchErrors.MERGE_CONFLICT,
                "patch has no root artifact");
    }
}
