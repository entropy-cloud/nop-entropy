package io.nop.artifactpatch.cli;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.applier.ApplyReport;
import io.nop.artifactpatch.core.applier.PatchApplier;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.util.concurrent.Callable;

@Command(name = "apply", description = "Apply a patch to a base jar or a base directory tree")
public class ApplyCommand implements Callable<Integer> {
    @Option(names = {"-p", "--patch"}, required = true, description = "patch .nap file")
    private Path patch;

    @Option(names = {"--base"}, description = "base jar path (mutually exclusive with --base-dir)")
    private Path base;

    @Option(names = {"--base-dir"}, description = "base directory tree (plan 2669 Phase 2: "
            + "manifest self-describes a kind: dir container)")
    private Path baseDir;

    @Option(names = {"-o", "--output"}, description = "output jar path")
    private Path output;

    @Option(names = {"--output-dir"}, description = "output directory tree")
    private Path outputDir;

    @Option(names = {"--in-place"}, description = "apply into --base-dir itself (journal, "
            + "lock and backup per §7.5)")
    private boolean inPlace;

    @Option(names = {"--verify"}, description = "verification mode: logical or exact")
    private String verify = "logical";

    @Option(names = {"--dry-run"}, description = "validate but do not write output")
    private boolean dryRun;

    @Override
    public Integer call() throws Exception {
        var mode = "exact".equals(verify)
                ? PatchApplier.Mode.EXACT : PatchApplier.Mode.LOGICAL;
        var options = dryRun
                ? PatchApplier.Options.dryRun(mode) : PatchApplier.Options.logical();
        ApplyReport report;
        if (baseDir != null) {
            if (base != null || output != null)
                throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                        "--base/--output and --base-dir/--output-dir/--in-place are "
                                + "mutually exclusive");
            if (outputDir == null && !inPlace)
                throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                        "--base-dir requires --output-dir or --in-place");
            if (outputDir != null && inPlace)
                throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                        "--output-dir and --in-place are mutually exclusive");
            report = new PatchApplier().applySet(patch, null, baseDir,
                    inPlace ? baseDir : outputDir, options, inPlace);
        } else {
            if (base == null || output == null)
                throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                        "either --base/--output or --base-dir/--output-dir is required");
            if (inPlace)
                throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                        "--in-place requires --base-dir");
            report = new PatchApplier().applySingle(patch, base, output, options);
        }
        System.out.println("state=" + report.overallState());
        return 0;
    }
}
