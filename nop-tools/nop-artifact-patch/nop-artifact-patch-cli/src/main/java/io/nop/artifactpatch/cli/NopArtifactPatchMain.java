package io.nop.artifactpatch.cli;

import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.applier.ApplyReport;
import io.nop.artifactpatch.core.creator.PatchCreator.CreateReport;
import io.nop.artifactpatch.core.merge.PatchMerger;
import io.nop.artifactpatch.core.merge.PatchMerger.MergeResult;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * Standalone nop-artifact-patch CLI (design §9). Entry point {@link #main} is the
 * only place allowed to call System.exit; embedded callers use {@link #run}.
 */
@Command(name = "nop-artifact-patch",
        mixinStandardHelpOptions = true,
        version = "nop-artifact-patch 1.0",
        description = "Jar / Spring Boot fat jar entry-level diff, patch and merge tool",
        subcommands = {CreateCommand.class, ApplyCommand.class, MergeCommand.class})
public class NopArtifactPatchMain implements Callable<Integer> {
    @Override
    public Integer call() {
        return 0; // no subcommand: picocli prints usage
    }

    public static int run(String[] args) {
        return run(args, System.out, System.err);
    }

    public static int run(String[] args, java.io.PrintStream out, java.io.PrintStream err) {
        try {
            // subcommands are declared via @Command(subcommands=...); adding them
            // again here made every subcommand invocation fail with
            // "Another subcommand named 'create' already exists" (plan 2669
            // Phase 2 wiring verification caught this)
            CommandLine cmd = new CommandLine(new NopArtifactPatchMain());
            cmd.setOut(new java.io.PrintWriter(out, true));
            cmd.setErr(new java.io.PrintWriter(err, true));
            return cmd.execute(args);
        } catch (Exception e) {
            err.println("error: " + e.getMessage());
            return 1;
        }
    }

    public static void main(String[] args) {
        System.exit(run(args));
    }
}
