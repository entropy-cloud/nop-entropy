package io.nop.jarpatch.cli;

import io.nop.jarpatch.core.applier.PatchApplier;
import io.nop.jarpatch.core.applier.ApplyReport;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.util.concurrent.Callable;

@Command(name = "apply", description = "Apply a patch to a base jar")
public class ApplyCommand implements Callable<Integer> {
    @Option(names = {"-p", "--patch"}, required = true, description = "patch .njp file")
    private Path patch;

    @Option(names = {"--base"}, required = true, description = "base jar path")
    private Path base;

    @Option(names = {"-o", "--output"}, required = true, description = "output jar path")
    private Path output;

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
        var report = new PatchApplier().applySingle(patch, base, output, options);
        System.out.println("state=" + report.overallState());
        return 0;
    }
}
