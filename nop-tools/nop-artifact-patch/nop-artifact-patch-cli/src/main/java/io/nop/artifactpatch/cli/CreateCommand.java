package io.nop.artifactpatch.cli;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.creator.DirPatchCreator;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.creator.StrategyConfig;
import io.nop.artifactpatch.core.creator.PatchCreator.CreateReport;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.util.concurrent.Callable;

@Command(name = "create", description = "Create a patch from base and target jars "
        + "or from base and target directory trees")
public class CreateCommand implements Callable<Integer> {
    @Option(names = {"--base"}, description = "base jar path (mutually exclusive with --base-tree)")
    private Path base;

    @Option(names = {"--target"}, description = "target jar path (mutually exclusive with --target-tree)")
    private Path target;

    @Option(names = {"--base-tree"}, description = "base directory tree (plan 2669 Phase 2: "
            + "produces a single kind: dir root patch)")
    private Path baseTree;

    @Option(names = {"--target-tree"}, description = "target directory tree")
    private Path targetTree;

    @Option(names = {"-o", "--output"}, required = true, description = "output patch path")
    private Path output;

    @Option(names = {"--force"}, description = "overwrite existing output")
    private boolean force;

    @Option(names = {"--allow-larger"}, description = "allow patch larger than target")
    private boolean allowLarger;

    @Option(names = {"--prefer-replace-all"}, description = "force whole-jar replace "
            + "(rejected for dir containers)")
    private boolean preferReplaceAll;

    @Option(names = {"--dry-run"}, description = "validate but do not write output")
    private boolean dryRun;

    @Option(names = {"--stored"}, description = "force entries written by the patch "
            + "(add/replace/nested) of the root artifact to STORED (§5.8 write-time "
            + "method policy; unchanged entries keep their original method)")
    private boolean stored;

    @Option(names = {"--strategy-config"}, description = "JSON strategy config (design §6.4): "
            + "default/rules with strategy auto|nested|replace|replace-all and delete "
            + "allow|deny; last matching rule wins; create-side only — apply never reads it")
    private Path strategyConfig;

    @Option(names = {"--mode"}, description = "upgrade: upgrade-package semantics — files "
            + "listed in the patch are replaced, unlisted files stay untouched; replace-all "
            + "is rejected; deletions produce an explicit warning")
    private String mode;

    @picocli.CommandLine.Spec
    private picocli.CommandLine.Model.CommandSpec spec;

    @Override
    public Integer call() throws Exception {
        CreateReport r;
        StrategyConfig config = strategyConfig == null ? null : StrategyConfig.load(strategyConfig);
        boolean upgrade = mode != null && "upgrade".equals(mode);
        if (mode != null && !upgrade)
            throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                    "unsupported --mode value; only 'upgrade' is supported").param("mode", mode);
        if (baseTree != null || targetTree != null) {
            if (base != null || target != null)
                throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                        "--base/--target and --base-tree/--target-tree are mutually exclusive");
            if (baseTree == null || targetTree == null)
                throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                        "--base-tree and --target-tree must be given together");
            DirPatchCreator.Options baseOptions = dryRun
                    ? DirPatchCreator.Options.dryRunOptions() : DirPatchCreator.Options.defaults();
            DirPatchCreator.Options options = new DirPatchCreator.Options(
                    baseOptions.dryRun(), baseOptions.preferReplaceAll(), config, upgrade);
            r = new DirPatchCreator().create(baseTree, targetTree, output, options);
        } else {
            if (base == null || target == null)
                throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                        "either --base/--target or --base-tree/--target-tree is required");
            var creator = new PatchCreator();
            var options = new PatchCreator.Options(allowLarger, preferReplaceAll, dryRun,
                    false, false, false, false, false, stored, config, upgrade);
            r = creator.create(base, target, output, options);
        }
        java.io.PrintWriter err = spec.commandLine().getErr();
        for (String warning : r.warnings())
            err.println("WARNING: " + warning);
        System.out.println("strategy=" + r.strategy()
                + " patch=" + r.patchSize()
                + " target=" + r.targetSize()
                + " saved=" + String.format("%.1f%%", r.savedRatio() * 100));
        return 0;
    }
}
