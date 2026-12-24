package io.nop.jarpatch.cli;

import io.nop.jarpatch.core.creator.PatchCreator;
import io.nop.jarpatch.core.creator.PatchCreator.CreateReport;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.util.concurrent.Callable;

@Command(name = "create", description = "Create a patch from base and target jars")
public class CreateCommand implements Callable<Integer> {
    @Option(names = {"--base"}, required = true, description = "base jar path")
    private Path base;

    @Option(names = {"--target"}, required = true, description = "target jar path")
    private Path target;

    @Option(names = {"-o", "--output"}, required = true, description = "output patch path")
    private Path output;

    @Option(names = {"--force"}, description = "overwrite existing output")
    private boolean force;

    @Option(names = {"--allow-larger"}, description = "allow patch larger than target")
    private boolean allowLarger;

    @Option(names = {"--prefer-replace-all"}, description = "force whole-jar replace")
    private boolean preferReplaceAll;

    @Option(names = {"--dry-run"}, description = "validate but do not write output")
    private boolean dryRun;

    @Override
    public Integer call() throws Exception {
        var creator = new PatchCreator();
        var options = new PatchCreator.Options(allowLarger, preferReplaceAll, dryRun,
                false, false, false, false, false);
        CreateReport r = creator.create(base, target, output, options);
        System.out.println("strategy=" + r.strategy()
                + " patch=" + r.patchSize()
                + " target=" + r.targetSize()
                + " saved=" + String.format("%.1f%%", r.savedRatio() * 100));
        return 0;
    }
}
