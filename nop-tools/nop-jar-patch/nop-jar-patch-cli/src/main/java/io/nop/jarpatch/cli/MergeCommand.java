package io.nop.jarpatch.cli;

import io.nop.jarpatch.core.merge.PatchMerger;
import io.nop.jarpatch.core.merge.PatchMerger.MergeResult;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;

@Command(name = "merge", description = "Merge multiple patches into one")
public class MergeCommand implements Callable<Integer> {
    @Option(names = {"--base"}, required = true, description = "base jar path")
    private Path base;

    @Option(names = {"-o", "--output"}, required = true, description = "merged patch output path")
    private Path output;

    @Option(names = {"--patches"}, required = true, split = ",", description = "comma-separated patch files (ordered)")
    private List<Path> patches;

    @Option(names = {"--allow-larger"}, description = "allow merged patch larger than target")
    private boolean allowLarger;

    @Override
    public Integer call() throws Exception {
        var result = new PatchMerger().merge(base, patches, output, allowLarger);
        System.out.println("merged " + result.patchesApplied() + " patches → "
                + result.mergedPatch() + " (" + result.patchSize() + " bytes)");
        return 0;
    }
}
