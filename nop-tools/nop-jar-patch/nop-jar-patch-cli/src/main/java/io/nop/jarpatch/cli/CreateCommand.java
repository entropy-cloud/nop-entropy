package io.nop.jarpatch.cli;

import io.nop.jarpatch.core.JarPatchException;
import io.nop.jarpatch.core.creator.DirPatchCreator;
import io.nop.jarpatch.core.creator.PatchCreator;
import io.nop.jarpatch.core.creator.PatchCreator.CreateReport;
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

    @Override
    public Integer call() throws Exception {
        CreateReport r;
        if (baseTree != null || targetTree != null) {
            if (base != null || target != null)
                throw new JarPatchException(io.nop.jarpatch.core.JarPatchErrors.SCHEMA_INVALID,
                        "--base/--target and --base-tree/--target-tree are mutually exclusive");
            if (baseTree == null || targetTree == null)
                throw new JarPatchException(io.nop.jarpatch.core.JarPatchErrors.SCHEMA_INVALID,
                        "--base-tree and --target-tree must be given together");
            DirPatchCreator.Options options = dryRun
                    ? DirPatchCreator.Options.dryRunOptions() : DirPatchCreator.Options.defaults();
            r = new DirPatchCreator().create(baseTree, targetTree, output, options);
        } else {
            if (base == null || target == null)
                throw new JarPatchException(io.nop.jarpatch.core.JarPatchErrors.SCHEMA_INVALID,
                        "either --base/--target or --base-tree/--target-tree is required");
            var creator = new PatchCreator();
            var options = new PatchCreator.Options(allowLarger, preferReplaceAll, dryRun,
                    false, false, false, false, false, stored);
            r = creator.create(base, target, output, options);
        }
        System.out.println("strategy=" + r.strategy()
                + " patch=" + r.patchSize()
                + " target=" + r.targetSize()
                + " saved=" + String.format("%.1f%%", r.savedRatio() * 100));
        return 0;
    }
}
