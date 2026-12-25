package io.nop.artifactpatch.cli;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.creator.StrategyConfig;
import io.nop.artifactpatch.core.merge.PatchMerger;
import io.nop.artifactpatch.core.merge.PatchMerger.MergeResult;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;

@Command(name = "merge", description = "Merge multiple patches into one")
public class MergeCommand implements Callable<Integer> {
    @Option(names = {"--base"}, description = "base jar path (mutually exclusive with --base-dir)")
    private Path base;

    @Option(names = {"--base-dir"}, description = "base directory tree for dir-container merge "
            + "(design §12.1-2)")
    private Path baseDir;

    @Option(names = {"-o", "--output"}, required = true, description = "merged patch output path")
    private Path output;

    @Option(names = {"--patches"}, required = true, split = ",", description = "comma-separated patch files (ordered)")
    private List<Path> patches;

    @Option(names = {"--allow-larger"}, description = "allow merged patch larger than target")
    private boolean allowLarger;

    @Option(names = {"--strategy-config"}, description = "JSON strategy config re-applied to "
            + "the final re-diff (design §12.1-5)")
    private Path strategyConfig;

    @Option(names = {"--mode"}, description = "upgrade: upgrade-package semantics for the "
            + "final re-diff")
    private String mode;

    @Option(names = {"--trust-patch"}, description = "explicitly trust signed input patches "
            + "(signatures are never inherited, design §12.1-6)")
    private boolean trustPatch;

    @Override
    public Integer call() throws Exception {
        if ((base == null) == (baseDir == null))
            throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                    "exactly one of --base or --base-dir is required");
        boolean upgrade = mode != null && "upgrade".equals(mode);
        if (mode != null && !upgrade)
            throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                    "unsupported --mode value; only 'upgrade' is supported").param("mode", mode);
        StrategyConfig config = strategyConfig == null ? null : StrategyConfig.load(strategyConfig);
        var result = new PatchMerger().merge(base != null ? base : baseDir, patches, output,
                allowLarger, new PatchMerger.Options(config, upgrade, trustPatch));
        System.out.println("merged " + result.patchesApplied() + " patches → "
                + result.mergedPatch() + " (" + result.patchSize() + " bytes)");
        return 0;
    }
}
